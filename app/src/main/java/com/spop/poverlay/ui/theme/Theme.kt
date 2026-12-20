package com.spop.poverlay.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.MaterialTheme
import androidx.compose.material.darkColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.spop.poverlay.Appearance

private val DarkColorPalette = darkColors(
        primary = Purple80,
        secondary = PurpleGrey80
)

@Composable
internal fun PTONOverlayTheme(
        darkTheme: Boolean = isSystemInDarkTheme(),
        appearance: Appearance = Appearance(),
        content: @Composable () -> Unit
) {
    val colors = DarkColorPalette

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = (if (appearance.greyscale) Color.LightGray else colors.primary).toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = darkTheme
        }
    }

    CompositionLocalProvider(LocalAppearance provides appearance) {
        MaterialTheme(
                colors = colors,
                typography = Typography,
                content = content
        )
    }
}
