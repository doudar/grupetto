package com.spop.poverlay.util

/**
 * One-dimensional scalar Kalman filter for smoothing noisy sensor telemetry.
 */
class KalmanFilter(
    private var processNoise: Float = 0.125f,
    private var sensorNoise: KalmanSmoothFactor = KalmanSmoothFactor.Normal,
    private var estimatedError: Float = 20f,
    initialValue: Float = 0f,
) {
    private val initialProcessNoise: Float = processNoise
    private val initialSensorNoise: KalmanSmoothFactor = sensorNoise
    private val initialEstimatedError: Float = estimatedError

    var kalmanGain: Float = 0f
    var currentValue: Float = initialValue

    /**
     * Restores filter noise and error-covariance parameters to their constructor defaults
     * while preserving [currentValue].
     */
    fun resetParameters() {
        processNoise = initialProcessNoise
        sensorNoise = initialSensorNoise
        estimatedError = initialEstimatedError
    }

    /**
     * Incorporates a new scalar measurement [value] and returns the updated state estimate.
     */
    fun update(value: Float): Float {
        estimatedError += processNoise
        kalmanGain = estimatedError / (estimatedError + sensorNoise.noise)
        currentValue += kalmanGain * (value - currentValue)
        estimatedError *= (1f - kalmanGain)
        return currentValue
    }
}
