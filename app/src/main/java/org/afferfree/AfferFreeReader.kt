package org.afferfree

import android.os.Build
import android.os.SystemClock
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.afferfree.client.AfferFree
import org.afferfree.protocol.BikeSession
import org.afferfree.protocol.FlatironSession
import org.afferfree.protocol.Prism
import org.afferfree.protocol.Titan
import org.afferfree.protocol.Transport
import org.afferfree.protocol.TreadSession
import org.afferfree.protocol.TreadStatus
import org.afferfree.protocol.V1
import org.afferfree.protocol.V1Session
import org.afferfree.protocol.V1Status

internal sealed interface EquipmentEvent
internal data class Waiting(
    val reason: String, val needsPermission: Boolean = false, val failedSensorRounds: Int = 0,
) : EquipmentEvent
internal data class Reading(
    val watts: Float = 0f, val rpm: Float = 0f, val resistance: Int = 0,
    val speedTenths: Int = 0, val inclineTenths: Int = 0,
    val source: String = AfferFree.USB,
    val actualResistance: Int = resistance, val motorPosition: Int? = null,
    val targetWatts: Int? = null, val adc: Int? = null, val tread: TreadStatus? = null,
    val receivedMs: Long? = null,
    val brakePosition: Int? = null, val systemState: Int? = null,
    val powerMode: Int? = null, val powerTargetResistance: Float? = null,
    val motorDriverId: Int? = null, val loadCellId: Int? = null,
    val aurora: AuroraReader.Sample? = null,
    val treadMetrics: TreadMetrics? = null,
) : EquipmentEvent

internal class UsbPermissionRequired : IOException("USB access required")

/** A failed session closes its transport before the next identification attempt. */
internal class AfferFreeReader @JvmOverloads constructor(
    private val machine: Machine,
    private val sensorData: (() -> SensorDataLink?)? = null,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val open: () -> Transport,
) {
    @Volatile private var titan: BikeSession? = null
    private val permissionResults = Channel<Unit>(Channel.CONFLATED)

    // Interrupt only the backoff. The same worker rechecks permission before opening USB.
    fun onUsbPermissionResult() {
        permissionResults.trySend(Unit)
    }

    fun setResistance(level: Int): Boolean {
        if (level !in 0..100) return false
        val current = titan ?: return false
        return try {
            current.setResistance(level)
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    val events = flow {
        var retryMs = 1_000L
        while (currentCoroutineContext().isActive) {
            var sensorRounds = 0
            try {
                readSession(onSensorRound = { sensorRounds++ }) {
                    sensorRounds = 0
                    retryMs = 1_000L
                }
                break
            } catch (e: SecurityException) {
                // Only UsbPermissionRequired confirms that Android can offer a grant.
                emit(Waiting("USB access denied"))
            } catch (e: IOException) {
                emit(Waiting(e.message ?: "Equipment connection lost", e is UsbPermissionRequired, sensorRounds))
            }
            withTimeoutOrNull(retryMs) { permissionResults.receive() }
            retryMs = (retryMs * 2).coerceAtMost(8_000L)
        }
    }

    private suspend fun FlowCollector<EquipmentEvent>.readSession(onSensorRound: () -> Unit, connected: () -> Unit) {
        when (machine) {
            Machine.BIKE -> {
                if (Build.VERSION.SDK_INT >= 24) {
                    sensorData?.invoke()?.use { link ->
                        runInterruptible { link.connect() }
                        readBike(connected, true) {
                            onSensorRound()
                            runInterruptible { link.poll() }
                        }
                        return
                    }
                }
                V1Session(open()).use { session ->
                    readBike(connected, false) { session.poll() }
                }
            }
            Machine.FLATIRON -> FlatironSession(open()).use { session ->
                while (currentCoroutineContext().isActive) {
                    val sample = session.poll()
                    connected()
                    emit(Reading(sample.watts.toFloat(), sample.rpm.toFloat(), sample.resistance,
                        brakePosition = sample.brakePosition, systemState = sample.systemState))
                    delay(FlatironSession.INTERVAL_MS.toLong())
                }
            }
            Machine.PLUS -> BikeSession(open()).use { session ->
                session.connect()
                titan = session
                try {
                    while (currentCoroutineContext().isActive) {
                        val sample = session.poll()
                        connected()
                        // Grupetto uses target resistance for its knob and command feedback.
                        emit(Reading(sample.powerRaw / 100f, sample.rpm.toFloat(), sample.target,
                            actualResistance = sample.resistance, motorPosition = sample.position,
                            targetWatts = sample.targetWatts, receivedMs = elapsedMs(),
                            powerMode = sample.powerMode.takeIf { sample.motorDriverId >= 0 },
                            powerTargetResistance = sample.powerTargetResistance.takeIf {
                                sample.motorDriverId >= 0 && sample.targetWatts != null && it.isFinite()
                            },
                            motorDriverId = sample.motorDriverId.takeIf { it >= 0 },
                            loadCellId = sample.loadCellId.takeIf { it >= 0 }))
                        delay(Titan.INTERVAL_MS.toLong())
                    }
                } finally {
                    titan = null
                }
            }
            Machine.TREAD -> open().let { port ->
                TreadSession(port, (port as? UsbPort)?.productId ?: Prism.PRODUCT)
            }.use { session ->
                session.connect()
                while (currentCoroutineContext().isActive) {
                    val sample = session.poll()
                    connected()
                    emit(Reading(speedTenths = sample.speed, inclineTenths = sample.incline, tread = sample))
                    delay(Prism.INTERVAL_MS.toLong())
                }
            }
            Machine.NONE -> emit(Waiting("Connect one supported USB controller and restart Grupetto."))
            else -> emit(Waiting("${machine.label} · diagnostics only"))
        }
    }

    private suspend fun FlowCollector<EquipmentEvent>.readBike(
        connected: () -> Unit, viaSensorData: Boolean, poll: suspend () -> V1Status,
    ) {
        var liveSensorData = false
        while (currentCoroutineContext().isActive) {
            val sample = try {
                poll()
            } catch (e: IOException) {
                if (!liveSensorData || (e !is SocketTimeoutException && e !is ProtocolException)) throw e
                // Retry one complete round on a proven Messenger binding. SensorDataLink
                // discards partial replies and gives the next round new request IDs.
                delay(V1.INTERVAL_MS.toLong())
                poll()
            }
            liveSensorData = viaSensorData
            connected()
            emit(Reading(sample.powerRaw / 100f, sample.rpm.toFloat(), sample.resistance,
                source = if (viaSensorData) AfferFree.SENSOR_DATA else AfferFree.USB,
                adc = sample.adc.takeIf { it >= 0 }))
            delay(V1.INTERVAL_MS.toLong())
        }
    }
}
