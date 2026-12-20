package com.spop.poverlay

import androidx.compose.ui.util.lerp

internal const val MaxOverlayTransparency = 70
private const val MinOverlayAlpha = (100 - MaxOverlayTransparency) / 100f

internal data class Appearance(
    val greyscale: Boolean = false,
    val overlayTransparency: Int = 0,
) {
    val overlayAlpha get() = 1f - overlayTransparency / 100f

    // Map the same slider to 50–30% opacity when minimized, so every step still
    // has an effect. The parent already applies overlayAlpha to the whole window.
    private val compactAlpha = lerp(.5f, MinOverlayAlpha, overlayTransparency.toFloat() / MaxOverlayTransparency)

    fun timerAlpha(minimizeProgress: Float): Float =
        lerp(1f, compactAlpha / overlayAlpha, minimizeProgress)
}
