package com.spop.poverlay.util

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.abs

private const val NON_ZERO_THRESHOLD = 0.01f
private const val NANOS_PER_MS = 1_000_000L

/**
 * Smooths scalar telemetry readings with a per-collector 1D [KalmanFilter], resetting filter
 * parameters if readings remain effectively zero for longer than [parameterTimeout] milliseconds
 * on a monotonic clock.
 */
fun Flow<Float>.smoothSensorValue(
    processNoise: Float = 20f,
    sensorNoise: KalmanSmoothFactor = KalmanSmoothFactor.Minimal,
    estimatedError: Float = 20f,
    parameterTimeout: Long = 30000L,
): Flow<Float> = flow {
    val kalmanFilter = KalmanFilter(
        processNoise = processNoise,
        sensorNoise = sensorNoise,
        estimatedError = estimatedError,
    )
    val timeoutNanos = parameterTimeout * NANOS_PER_MS
    var lastNonZeroNanos = System.nanoTime()
    collect { sensorValue ->
        val nowNanos = System.nanoTime()
        if (nowNanos - lastNonZeroNanos > timeoutNanos) {
            kalmanFilter.resetParameters()
        }
        if (abs(sensorValue) > NON_ZERO_THRESHOLD) {
            lastNonZeroNanos = nowNanos
        }
        emit(kalmanFilter.update(sensorValue))
    }
}
