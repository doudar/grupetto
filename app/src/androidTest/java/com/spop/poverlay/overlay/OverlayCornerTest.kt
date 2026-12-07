package com.spop.poverlay.overlay

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.spop.poverlay.ConfigurationRepository
import com.spop.poverlay.sensor.DeadSensorDetector
import com.spop.poverlay.sensor.interfaces.DummySensorInterface
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class OverlayCornerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun aDockChangeNeverSlidesOrMeasuresAnExpandedBarWhileMinimized() {
        val minimized = MutableStateFlow(true)
        val edge = mutableStateOf(OverlayLocation.Bottom)
        val offsets = mutableListOf<Float>()
        val horizontalHeights = mutableListOf<Int>()
        val activity = compose.activity
        val sensor = DummySensorInterface()
        compose.runOnUiThread {
            val context = activity.lifecycleScope.coroutineContext
            val config = ConfigurationRepository(activity, activity, "corner-test")
            val timer = OverlayTimerViewModel(config, sensor.power, context)
            val readings = OverlaySensorViewModel(activity.application, sensor,
                DeadSensorDetector(sensor, context), timer, context)
            compose.setContent {
                Overlay(readings, timer, minimized, { minimized.value = !minimized.value },
                    110.dp, edge, Modifier, { offset, _ -> offsets.add(offset) },
                    { size, location -> if (!location.isSide) horizontalHeights.add(size.height) }, {})
            }
        }
        compose.waitForIdle()
        val compactHeight = compose.runOnIdle { horizontalHeights.last() }
        compose.mainClock.autoAdvance = false
        for (dock in listOf(OverlayLocation.Right, OverlayLocation.Top, OverlayLocation.Left, OverlayLocation.Bottom)) {
            compose.runOnIdle { edge.value = dock }
            compose.mainClock.advanceTimeBy(200)
            compose.waitForIdle()
        }
        compose.runOnIdle {
            assertTrue("A corner drag started the minimize slide", offsets.all { it == 0f })
            assertTrue("Expanded content appeared while turning a corner", horizontalHeights.all { it == compactHeight })
            offsets.clear()
            minimized.value = false
        }
        compose.mainClock.advanceTimeBy(200)
        compose.runOnIdle {
            assertTrue("An explicit expand should still slide", offsets.any { it != 0f })
            assertTrue(horizontalHeights.last() > compactHeight)
        }
    }
}
