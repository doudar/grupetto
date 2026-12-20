package com.spop.poverlay

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.filters.SdkSuppress
import com.spop.poverlay.ui.theme.PTONOverlayTheme
import com.spop.poverlay.ui.theme.greyscale
import com.spop.poverlay.ui.theme.overlayAppearance
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class AppearanceSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    @SdkSuppress(minSdkVersion = 26) // captureToImage uses PixelCopy
    fun settingsAndRunningOverlayShareGreyscaleButOnlyTheOverlayFades() {
        val activity = compose.activity
        val prefs = "appearance-test"
        activity.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().clear().apply()
        val settings = compose.runOnIdle { ConfigurationRepository(activity, activity, prefs) }
        val overlay = compose.runOnIdle { ConfigurationRepository(activity, activity, prefs) }
        compose.setContent {
            PTONOverlayTheme(appearance = settings.appearance.collectAsState().value) {
                Column(Modifier.background(Color.Black)) {
                    AppearanceSettings(settings::setGreyscale, settings::setOverlayTransparency)
                    Box(Modifier.testTag("settings").size(32.dp).greyscale().background(Color.Yellow))
                    Box(Modifier.testTag("overlay").size(32.dp)
                        .overlayAppearance(overlay.appearance.collectAsState().value).background(Color.Yellow))
                }
            }
        }
        fun pixel(tag: String) = compose.onNodeWithTag(tag).captureToImage().toPixelMap()[1, 1]
        val toggle = compose.onNodeWithContentDescription("Greyscale")
        val slider = compose.onNodeWithContentDescription("Overlay transparency")
        assertEquals(Color.Yellow, pixel("overlay"))
        toggle.assertIsOff().performClick().assertIsOn()
        val grey = pixel("settings")
        assertEquals(grey.red, grey.green, .01f)
        assertEquals(grey.red, grey.blue, .01f)
        assertEquals(grey, pixel("overlay"))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(35f) }
        compose.onNodeWithText("35%").assertIsDisplayed()
        assertEquals(grey, pixel("settings"))
        assertEquals(grey.red * .65f, pixel("overlay").red, .01f)
        toggle.performClick().assertIsOff()
        assertEquals(.65f, pixel("overlay").red, .01f)
        assertEquals(0f, pixel("overlay").blue, .01f)
        slider.performTouchInput { swipe(center, centerRight) }
        compose.onNodeWithText("70%").assertIsDisplayed()
        slider.performTouchInput { swipe(centerRight, center) }
        compose.onNodeWithText("35%").assertIsDisplayed()
    }
}
