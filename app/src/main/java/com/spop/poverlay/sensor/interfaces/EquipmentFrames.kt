package com.spop.poverlay.sensor.interfaces

import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import org.afferfree.client.AfferFree.*

/** A real, selected sensor. Preview and demo data must never leave the app through AfferFree. */
internal interface LiveEquipment : SensorInterface {
    val frames: Flow<Bundle?>
}

internal fun Flow<SensorInterface?>.equipmentFrames() = flatMapLatest { sensor ->
    (sensor as? LiveEquipment)?.frames ?: flowOf(null)
}.buffer(0)

/** Capture one complete hardware update before the individual UI flows can diverge. No
 * Bundle allocation on an ordinary ride. A slow Binder client must never block a sensor. */
abstract class EquipmentReader : LiveEquipment {
    internal val outgoing = MutableSharedFlow<Bundle>(extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST)
    final override val frames: Flow<Bundle> get() = outgoing

    internal inline fun publishFrame(build: () -> Bundle) {
        if (outgoing.subscriptionCount.value != 0) outgoing.tryEmit(build())
    }
}

// Grupetto's native reader is neither direct USB nor SensorData. Keep USB-only clients isolated.
internal const val NATIVE_SOURCE = "grupetto_native"

internal fun bikeFrame(
    source: String, watts: Float, rpm: Int, resistance: Int, target: Int? = null,
    motorPosition: Int? = null, targetWatts: Int? = null, adc: Int? = null,
    received: Long = SystemClock.elapsedRealtime(),
) = Bundle().apply {
    putString(MACHINE, if (target == null) BIKE else BIKE_PLUS)
    putString(SOURCE, source)
    putLong(RECEIVED_MS, received)
    putDouble(WATTS, watts.toDouble())
    putInt(RPM, rpm)
    putInt(RESISTANCE, resistance)
    target?.let { putInt(TARGET_RESISTANCE, it) }
    motorPosition?.let { putInt(MOTOR_POSITION, it) }
    targetWatts?.let { putInt(TARGET_WATTS, it) }
    adc?.let { putInt(ADC, it) }
}

/** FlatIron has no Titan target. A stock core snapshot has no raw brake or state either. */
internal fun flatironFrame(
    source: String, watts: Float, rpm: Int, resistance: Int, brake: Int? = null, state: Int? = null,
    received: Long = SystemClock.elapsedRealtime(),
) = bikeFrame(source, watts, rpm, resistance, received = received).apply {
    putString(MACHINE, FLATIRON)
    brake?.let { putInt(BRAKE_POSITION, it) }
    state?.let { putInt(SYSTEM_STATE, it) }
}

internal fun treadFrame(
    source: String, speed: Int, incline: Int, targetSpeed: Int, targetIncline: Int,
    maxSpeed: Int, maxIncline: Int, rpm: Int, key: Int, person: Int, locked: Boolean? = null,
) = Bundle().apply {
    putString(MACHINE, TREAD)
    putString(SOURCE, source)
    putLong(RECEIVED_MS, SystemClock.elapsedRealtime())
    putDouble(SPEED_MPH, speed / 10.0)
    putDouble(GRADE_PERCENT, incline / 10.0)
    putDouble(TARGET_SPEED_MPH, targetSpeed / 10.0)
    putDouble(TARGET_GRADE_PERCENT, targetIncline / 10.0)
    putDouble(MAX_SPEED_MPH, maxSpeed / 10.0)
    putDouble(MAX_GRADE_PERCENT, maxIncline / 10.0)
    putInt(MOTOR_RPM, rpm)
    putInt(SAFETY_KEY, key)
    putInt(PERSON_PRESENT, person)
    locked?.let { putBoolean(TREAD_LOCKED, it) }
}
