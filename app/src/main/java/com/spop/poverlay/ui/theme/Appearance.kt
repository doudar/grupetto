package com.spop.poverlay.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.withSaveLayer
import com.spop.poverlay.Appearance

internal val LocalAppearance = compositionLocalOf { Appearance() }

// Dialogs have their own windows, so each needs the same filter as the settings surface.
@Composable
internal fun Modifier.greyscale(): Modifier =
    if (LocalAppearance.current.greyscale) then(settingsGreyscale) else this

private val settingsGreyscale = greyscaleLayer(1f)

@Composable
internal fun Modifier.overlayAppearance(appearance: Appearance): Modifier = then(remember(appearance) {
    if (appearance.greyscale) greyscaleLayer(appearance.overlayAlpha)
    else Modifier.alpha(appearance.overlayAlpha)
})

// One filter covers text, vector icons and the Android chart on older tablets too.
// Combine transparency with desaturation so the two settings only need one layer.
private fun greyscaleLayer(opacity: Float) = Modifier.drawWithCache {
    val bounds = size.toRect()
    val paint = Paint().apply {
        colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
        alpha = opacity
    }
    onDrawWithContent {
        drawContext.canvas.withSaveLayer(bounds, paint) { drawContent() }
    }
}
