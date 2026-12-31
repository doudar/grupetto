package com.spop.poverlay.util

/**
 * Measurement-noise presets and custom values controlling [KalmanFilter] smoothing strength.
 */
sealed class KalmanSmoothFactor(val noise: Float) {
    object Heavy : KalmanSmoothFactor(32f)
    object Normal : KalmanSmoothFactor(16f)
    object Light : KalmanSmoothFactor(8f)
    object Minimal : KalmanSmoothFactor(4f)
    class Custom(smoothNoise: Float) : KalmanSmoothFactor(smoothNoise)
}
