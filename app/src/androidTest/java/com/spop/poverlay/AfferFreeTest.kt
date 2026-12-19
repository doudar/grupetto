package com.spop.poverlay

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.spop.poverlay.sensor.interfaces.EquipmentSensorInterface
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.afferfree.AfferFreeService
import org.afferfree.Machine
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AfferFreeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun checkboxSelectsEitherSourceAndOnlyOffersUsbPermissionWhenNeeded() {
        val selected = mutableStateOf(false)
        val enabled = mutableStateOf(true)
        var requests = 0
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                AfferFreeSetting(selected.value, enabled.value, EquipmentStatus("USB access required", true),
                    { selected.value = it }, { requests++ })
            }
        }
        val checkbox = compose.onNode(isToggleable())
        checkbox.assertIsOff().performClick()
        checkbox.assertIsOn()
        compose.onNodeWithText("Request USB access").performClick()
        assertEquals(1, requests)
        checkbox.performClick().assertIsOff()
        // Automatic fallback can also need a USB grant.
        compose.onNodeWithText("Request USB access").assertExists()
        compose.runOnIdle { enabled.value = false }
        checkbox.assertIsNotEnabled()
    }

    @Test fun multipleConsumersBindOnePrivateServiceAndReleaseItOnStop() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val component = ComponentName(target, AfferFreeService::class.java)
        assertFalse(target.packageManager.getServiceInfo(component, 0).exported)
        val binds = AtomicInteger()
        val unbinds = AtomicInteger()
        val context = object : ContextWrapper(target) {
            override fun bindService(intent: Intent, connection: ServiceConnection, flags: Int): Boolean {
                assertEquals(component, intent.component)
                assertNull(intent.action)
                binds.incrementAndGet()
                return super.bindService(intent, connection, flags)
            }

            override fun unbindService(connection: ServiceConnection) {
                super.unbindService(connection)
                unbinds.incrementAndGet()
            }
        }
        val owner = SupervisorJob()
        try {
            // NONE deliberately cannot open hardware, even when this test runs on a real tablet.
            val sensor = EquipmentSensorInterface(context, CoroutineScope(owner), Machine.NONE, true)
            assertNull(sensor.bikeControl)
            repeat(2) { index ->
                val first = launch { sensor.power.collect { fail("Unexpected offline power") } }
                val second = launch { sensor.cadence.collect { fail("Unexpected offline cadence") } }
                withTimeout(5000) {
                    while (binds.get() <= index) delay(10)
                    sensor.status.first { it.message.contains("Connect one") }
                }
                first.cancelAndJoin()
                assertEquals(index, unbinds.get())
                second.cancelAndJoin()
                withTimeout(5000) { while (unbinds.get() <= index) delay(10) }
                assertEquals(index + 1, binds.get())
                assertEquals(index + 1, unbinds.get())
            }
        } finally {
            owner.cancelAndJoin()
        }
    }
}
