package com.spop.poverlay.sensor.interfaces

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlin.math.sin

/**
 * Synthetic [SensorInterface] emitting deterministic periodic telemetry for emulator and UI testing.
 */
class DummySensorInterface : SensorInterface {
    override val power: Flow<Float> = flow {
        while (currentCoroutineContext().isActive) {
            for (step in 0..RAMP_STEPS) {
                emit(step * POWER_STEP_WATTS)
                delay(SAMPLE_INTERVAL_MS)
            }
            repeat(HOLD_EMISSIONS) {
                emit(PEAK_POWER_WATTS)
                delay(SAMPLE_INTERVAL_MS)
            }
            for (step in RAMP_STEPS downTo 0) {
                emit(step * POWER_STEP_WATTS)
                delay(SAMPLE_INTERVAL_MS)
            }
            repeat(HOLD_EMISSIONS) {
                emit(0f)
                delay(SAMPLE_INTERVAL_MS)
            }
        }
    }

    override val cadence: Flow<Float> = sinusoidalStream(MAX_CADENCE_RPM)

    override val resistance: Flow<Float> = sinusoidalStream(MAX_RESISTANCE)

    private fun sinusoidalStream(maxValue: Float): Flow<Float> = flow {
        val halfAmplitude = maxValue / 2.0
        var angleDegrees = 0
        while (currentCoroutineContext().isActive) {
            val radians = Math.toRadians(angleDegrees.toDouble())
            emit(((sin(radians) + 1.0) * halfAmplitude).toFloat())
            angleDegrees = (angleDegrees + PHASE_STEP_DEGREES) % FULL_CIRCLE_DEGREES
            delay(SAMPLE_INTERVAL_MS)
        }
    }

    private companion object {
        const val SAMPLE_INTERVAL_MS = 100L
        const val RAMP_STEPS = 20
        const val POWER_STEP_WATTS = 4f
        const val PEAK_POWER_WATTS = 80f
        const val HOLD_EMISSIONS = 101
        const val MAX_CADENCE_RPM = 150f
        const val MAX_RESISTANCE = 100f
        const val PHASE_STEP_DEGREES = 10
        const val FULL_CIRCLE_DEGREES = 360
    }
}
