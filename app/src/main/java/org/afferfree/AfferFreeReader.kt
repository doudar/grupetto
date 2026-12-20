package org.afferfree

import android.os.Build
import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.afferfree.protocol.BikeSession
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
    val reason: String, val needsPermission: Boolean = false, val failedSensorRound: Boolean = false,
) : EquipmentEvent
internal data class Reading(
    val watts: Float = 0f, val rpm: Float = 0f, val resistance: Int = 0,
    val speedTenths: Int = 0, val inclineTenths: Int = 0,
    val sensorData: Boolean = false,
    val actualResistance: Int = resistance, val motorPosition: Int? = null,
    val targetWatts: Int? = null, val adc: Int? = null, val tread: TreadStatus? = null,
    val receivedMs: Long? = null,
) : EquipmentEvent

internal class UsbPermissionRequired : IOException("USB access required")

/** A failed round closes the current session before the next identification attempt. */
internal class AfferFreeReader(
    private val machine: Machine,
    private val sensorData: (() -> SensorDataLink?)? = null,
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
            var readingSensorData = false
            try {
                readSession(onSensorData = { readingSensorData = true }) { retryMs = 1_000L }
                break
            } catch (e: SecurityException) {
                // Only UsbPermissionRequired confirms that Android can offer a grant.
                emit(Waiting("USB access denied"))
            } catch (e: IOException) {
                emit(Waiting(e.message ?: "Equipment connection lost", e is UsbPermissionRequired, readingSensorData))
            }
            withTimeoutOrNull(retryMs) { permissionResults.receive() }
            retryMs = (retryMs * 2).coerceAtMost(8_000L)
        }
    }

    private suspend fun FlowCollector<EquipmentEvent>.readSession(onSensorData: () -> Unit, connected: () -> Unit) {
        when (machine) {
            Machine.BIKE -> {
                if (Build.VERSION.SDK_INT >= 24) {
                    sensorData?.invoke()?.use { link ->
                        runInterruptible { link.connect() }
                        onSensorData()
                        readBike(connected, true) { runInterruptible { link.poll() } }
                        return
                    }
                }
                V1Session(open()).use { session ->
                    readBike(connected, false) { session.poll() }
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
                            targetWatts = sample.targetWatts))
                        delay(Titan.INTERVAL_MS.toLong())
                    }
                } finally {
                    titan = null
                }
            }
            Machine.TREAD -> TreadSession(open()).use { session ->
                session.connect()
                while (currentCoroutineContext().isActive) {
                    val sample = session.poll()
                    connected()
                    emit(Reading(speedTenths = sample.speed, inclineTenths = sample.incline, tread = sample))
                    delay(Prism.INTERVAL_MS.toLong())
                }
            }
            Machine.NONE -> emit(Waiting("Connect one supported USB controller and restart Grupetto."))
        }
    }

    private suspend fun FlowCollector<EquipmentEvent>.readBike(
        connected: () -> Unit, viaSensorData: Boolean, poll: suspend () -> V1Status,
    ) {
        while (currentCoroutineContext().isActive) {
            val sample = poll()
            connected()
            emit(Reading(sample.powerRaw / 100f, sample.rpm.toFloat(), sample.resistance,
                sensorData = viaSensorData, adc = sample.adc.takeIf { it >= 0 }))
            delay(V1.INTERVAL_MS.toLong())
        }
    }
}
