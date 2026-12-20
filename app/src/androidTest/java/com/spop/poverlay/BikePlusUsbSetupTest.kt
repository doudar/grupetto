package com.spop.poverlay

import androidx.compose.foundation.layout.width
import androidx.compose.material.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.spop.poverlay.overlay.SensorWarningBar
import com.spop.poverlay.overlay.sensorWarning
import com.spop.poverlay.sensor.interfaces.EquipmentProvider
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import com.spop.poverlay.ui.theme.PTONOverlayTheme
import org.afferfree.Machine
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class BikePlusUsbSetupTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(compose).around(UiTestDiagnostics(compose))
    private val waiting = EquipmentStatus("USB access required", usbPermissionFor = Machine.PLUS,
        provider = EquipmentProvider.BuiltIn)
    private val connected = EquipmentStatus("Connected", connected = true, provider = EquipmentProvider.BuiltIn)
    private val request = "Request USB access"

    @Test fun onlyTheResumedBikePlusConsoleAsksAndTheCardCanRetry() {
        val owner = compose.runOnUiThread {
            object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.STARTED }
            }
        }
        val status = mutableStateOf(waiting)
        var prompts = 0
        var retries = 0
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                BikePlusUsbPrompt(status.value) { prompts++ }
                PTONOverlayTheme {
                    Surface {
                        EquipmentCheck(Modifier.width(320.dp), status.value, isTread = false,
                            hasReadings = true, ergReady = false) { retries++ }
                    }
                }
            }
        }
        compose.runOnIdle {
            assertEquals(0, prompts)
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.waitUntil(5_000) { prompts == 1 }
        compose.onNodeWithText("Pedal or walk a few seconds").assertDoesNotExist()
        compose.onNodeWithText(request).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            status.value = connected
        }
        compose.onNodeWithText("Bike found").assertIsDisplayed()
        compose.onNodeWithText(request).assertDoesNotExist()
        for (other in listOf(waiting.copy(usbPermissionFor = Machine.BIKE), waiting.copy(usbPermissionFor = Machine.TREAD),
            waiting.copy(provider = EquipmentProvider.Installed))) {
            compose.runOnIdle { status.value = other }
            compose.onNodeWithText(request).assertDoesNotExist()
        }
        compose.runOnIdle { assertEquals(1, prompts) }
    }

    @Test fun overlayCanRequestAccessBeforeTheSensorTimeoutAndClearsOnConnection() {
        val status = mutableStateOf(waiting)
        var requests = 0
        compose.setContent {
            sensorWarning(status.value, timedOut = false)?.let { warning ->
                SensorWarningBar(warning, { requests++ }, { }, Modifier.width(304.dp))
            }
        }
        compose.onNodeWithText("Dismiss").assertIsDisplayed()
        compose.onNodeWithText(request).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, requests)
            status.value = connected
        }
        compose.onNodeWithText(request).assertDoesNotExist()
    }
}
