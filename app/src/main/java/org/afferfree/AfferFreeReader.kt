package org.afferfree

import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.isActive
import org.afferfree.protocol.BikeSession
import org.afferfree.protocol.Prism
import org.afferfree.protocol.Titan
import org.afferfree.protocol.Transport
import org.afferfree.protocol.TreadSession
import org.afferfree.protocol.V1
import org.afferfree.protocol.V1Session

internal sealed interface EquipmentEvent
internal data class Waiting(val reason: String, val needsPermission: Boolean = false) : EquipmentEvent
internal data class Reading(
    val watts: Float = 0f, val rpm: Float = 0f, val resistance: Int = 0,
    val speedTenths: Int = 0, val inclineTenths: Int = 0,
) : EquipmentEvent

internal class UsbPermissionRequired : IOException("USB access required")

/** One direct session. A failed round closes the port before the next identification attempt. */
internal class AfferFreeReader(private val machine: Machine, private val open: () -> Transport) {
    @Volatile private var titan: BikeSession? = null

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

    val events = flow<EquipmentEvent> {
        when (machine) {
            Machine.BIKE -> V1Session(open()).use { session ->
                while (currentCoroutineContext().isActive) {
                    val sample = session.poll()
                    emit(Reading(sample.powerRaw / 100f, sample.rpm.toFloat(), sample.resistance))
                    delay(V1.INTERVAL_MS.toLong())
                }
            }
            Machine.PLUS -> BikeSession(open()).use { session ->
                session.connect()
                titan = session
                try {
                    while (currentCoroutineContext().isActive) {
                        val sample = session.poll()
                        // Grupetto uses target resistance for its knob and command feedback.
                        emit(Reading(sample.powerRaw / 100f, sample.rpm.toFloat(), sample.target))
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
                    emit(Reading(speedTenths = sample.speed, inclineTenths = sample.incline))
                    delay(Prism.INTERVAL_MS.toLong())
                }
            }
            Machine.NONE -> emit(Waiting("Connect one supported USB controller and restart Grupetto."))
        }
    }.retryWhen { error, _ ->
        when (error) {
            is SecurityException -> emit(Waiting("USB access denied", needsPermission = true))
            is IOException -> emit(Waiting(error.message ?: "USB connection lost", error is UsbPermissionRequired))
            else -> return@retryWhen false
        }
        delay(2_000)
        true
    }
}
