package com.spop.poverlay.calibration

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import androidx.compose.material.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.spop.poverlay.UiTestDiagnostics
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class CalibrationActivationUiTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(compose).around(UiTestDiagnostics(compose))
    private val baseline = List(31) { 1000 + it * 100 }
    private fun isolated(block: suspend (GrupettoCalibrationManager, Context) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "activation-${System.nanoTime()}"
        val directory = File(context.cacheDir, id).apply { mkdirs() }
        val fixture = object : ContextWrapper(context) {
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences("$id-$name", mode)
        }
        val manager = withContext(Dispatchers.Main) { GrupettoCalibrationManager(fixture) }
        try { block(manager, fixture) }
        finally {
            withContext(Dispatchers.Main) { manager.record(false, null); manager.deactivate("Fixture finished") }
            directory.deleteRecursively()
            fixture.getSharedPreferences("grupetto-power-calibration", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    private fun show(manager: GrupettoCalibrationManager) {
        compose.setContent { MaterialTheme {
            GrupettoCalibrationPanel(manager.state.collectAsState().value, {}, manager::activate, {}, {})
        } }
    }

    @Test fun afferFreeRetainsActiveTableAndKeepsHeatingThroughMissingAd() = isolated { manager, _ ->
        val point = CalibrationSample(2000.0, 80.0, 200.0, 220.0, 1)
        val capture = CalibrationCapture("bike", "meter", 2040490L, baseline, listOf(point))
        val profile = updateUnifiedCalibration(capture, null)
        withContext(Dispatchers.Main) {
            manager.importBackup(CalibrationBackup(null, profile))
            manager.activate(true)
        }
        withTimeout(5000) { manager.state.first { it.active } }
        val now = SystemClock.elapsedRealtime()
        assertEquals(220f, manager.afferFreePower(now, 200.0, 80.0, 33, 2000)!!, .001f)
        assertEquals(CalibrationFrame(now, 2000, 80.0, 200.0, "bike", 1, 33),
            manager.livePosition.value!!.frame)
        assertNotNull(manager.flywheelTemperature.temperatureAt(now))
        assertNull(manager.afferFreePower(now + 250, 200.0, 80.0, 33, null))
        assertEquals(now + 250, manager.flywheelTemperature.temperatureAt(now + 250)!!.estimatedAt)
        assertNull(manager.livePosition.value)
        assertNull(manager.afferFreePosition)
        assertFalse(manager.state.value.verified)
        assertNull(manager.afferFreePower(now + 500, 200.0, 80.0, 33, 9999))
        assertTrue(manager.state.value.active)
        assertEquals(220f, manager.afferFreePower(now + 750, 200.0, 80.0, 33, 2000)!!, .001f)
        manager.clearVerification()
        assertNull(manager.afferFreePosition)
        assertNull(manager.correctedPower(CalibrationFrame(now + 1000, 2000, 80.0, 200.0, "bike", 1)))
        assertEquals(profile, CalibrationBackup.decode(manager.exportBackup()).saved)
    }

    @Test fun firstCaptureAfterSwitchUsesLastNativeBikeAndTemperatureCheckpoint() = isolated { manager, context ->
        manager.record(false, null)
        manager.flywheelTemperature.setRoomTemperature(80.0)
        manager.verifyBaseline(baseline)
        manager.correctedPower(CalibrationFrame(SystemClock.elapsedRealtime(), 2000, 80.0, 300.0, "bike", 1))
        manager.clearVerification()
        withTimeout(5000) {
            while (!context.getSharedPreferences("grupetto-power-calibration", Context.MODE_PRIVATE)
                    .contains("bikeBaseline")) delay(10)
        }
        delay(100)
        manager.flywheelTemperature.saveBeforeRestart()
        val restarted = withContext(Dispatchers.Main) { GrupettoCalibrationManager(context) }
        restarted.record(false, null)
        assertEquals(80.0, restarted.flywheelTemperature.state.value.roomFahrenheit, 0.0)
        assertTrue(restarted.flywheelTemperature.state.value.fahrenheit > 80.0)
        val now = SystemClock.elapsedRealtime()
        assertNull(restarted.afferFreePower(now, 200.0, 80.0, 33, 2000))
        assertEquals(baseline, restarted.afferFreePosition!!.baseline)
        assertEquals("bike", restarted.afferFreePosition!!.frame.frameSerial)
        assertFalse(restarted.state.value.active)
        val wrong = CalibrationCapture("other-bike", "meter", 2040490L, baseline,
            listOf(CalibrationSample(2000.0, 80.0, 200.0, 220.0, 1)))
        val backup = CalibrationBackup(null, updateUnifiedCalibration(wrong, null))
        assertTrue(runCatching { restarted.importBackup(backup) }.exceptionOrNull() is CalibrationBaselineMismatch)
    }

    @Test fun afferFreeAndAffernetApplyTheSameThermalCellToTheSameRawPacket() = isolated { manager, _ ->
        val point = CalibrationSample(2000.0, 80.0, 200.0, 220.0, 1000,
            observation = CalibrationObservation(1000, 1000), temperature = CalibrationTemperature(60.0, 70.0, 1000))
        val capture = CalibrationCapture("bike", "meter", 2040490L, baseline, listOf(point))
        val profile = updateUnifiedCalibration(capture, null)
        assertEquals(1, profile.table!!.thermalCells.size)
        withContext(Dispatchers.Main) {
            manager.importBackup(CalibrationBackup(profile, null))
            manager.activate(true)
        }
        withTimeout(5000) { manager.state.first { it.active } }
        manager.verifyBaseline(baseline)
        val now = SystemClock.elapsedRealtime()
        val frame = CalibrationFrame(now, 2000, 80.0, 200.0, "bike", 1, 33)
        val native = checkNotNull(manager.correctedPower(frame))
        val original = manager.flywheelTemperature.temperatureAt(now)
        manager.clearVerification()
        val direct = manager.afferFreePower(now, frame.nativeWatts, frame.rpm, 33, frame.ad)
        assertEquals(native, direct)
        assertEquals(original, manager.flywheelTemperature.temperatureAt(now))
        assertEquals(CalibrationTablePosition(frame, baseline), manager.livePosition.value)
    }

    @Test fun firstRecordedPointEnablesExplicitActivationAndSurvivesRestart() = isolated { manager, context ->
        withContext(Dispatchers.Main) { manager.record(true, null); manager.verifyBaseline(baseline) }
        show(manager)
        compose.onNodeWithContentDescription("Activate calibration").assertIsNotEnabled().assertIsOff()
        val point = CalibrationSample(2000.0, 80.0, 200.0, 220.0, System.currentTimeMillis() + 1000)
        val capture = CalibrationCapture("activation-bike", "meter", 2040490L, baseline, listOf(point))
        withContext(Dispatchers.Main) { manager.accept(capture) }
        assertFalse(manager.state.value.active)
        compose.onNodeWithContentDescription("Activate calibration").assertIsEnabled().performClick()
        compose.waitUntil(5000) { manager.state.value.active }
        compose.onNodeWithContentDescription("Activate calibration").assertIsOn()
        withContext(Dispatchers.Main) { manager.record(false, null) }
        assertEquals(220f, manager.correctedPower(CalibrationFrame(SystemClock.elapsedRealtime(),
            4000, 120.0, 200.0, capture.frameSerial, 1))!!, .001f)
        val saved = CalibrationBackup.decode(manager.exportBackup())
        assertEquals(listOf(point), saved.saved!!.capture.samples)
        val restarted = withContext(Dispatchers.Main) { GrupettoCalibrationManager(context) }
        restarted.exportBackup() // Wait for initialization.
        assertTrue(restarted.state.value.active)
        assertTrue(restarted.state.value.canActivate)
        assertEquals(1, restarted.state.value.activeCount)
        withContext(Dispatchers.Main) { restarted.deactivate("Off remains explicit") }
        val off = withContext(Dispatchers.Main) { GrupettoCalibrationManager(context) }
        off.exportBackup()
        assertFalse(off.state.value.active)
        assertTrue(off.state.value.canActivate)
    }

    @Test fun zeroPointsStayDisabledAndRuntimeRejectsStaleReadyTable() = isolated { manager, _ ->
        val point = CalibrationSample(2000.0, 80.0, 200.0, 220.0, 1)
        val table = GrupettoCalibrationFitter.fit(baseline, listOf(point))!!.copy(sampleCount = 0, ready = true)
        val empty = GrupettoCalibrationProfile(CalibrationCapture("activation-bike", "meter", 2040490L,
            baseline, emptyList()), table)
        withContext(Dispatchers.Main) { manager.importBackup(CalibrationBackup(empty, null)) }
        show(manager)
        compose.onNodeWithContentDescription("Activate calibration").assertIsNotEnabled().assertIsOff()
        withContext(Dispatchers.Main) { manager.activate(true) }
        compose.waitUntil(5000) { manager.state.value.message == "Record at least one valid effort to activate" }
        assertFalse(manager.state.value.active)
        assertFalse(manager.state.value.canActivate)
        assertNull(CalibrationBackup.decode(manager.exportBackup()).saved)
    }

    @Test fun anExistingSparseDraftCanActivateWithoutASecondRecording() = isolated { manager, _ ->
        val point = CalibrationSample(2000.0, 80.0, 200.0, 220.0, 1)
        val old = GrupettoCalibrationProfile(CalibrationCapture("activation-bike", "meter", 2040490L,
            baseline, listOf(point)), GrupettoCalibrationFitter.fit(baseline, listOf(point))!!.copy(ready = false))
        val decoded = CalibrationBackup.decode(CalibrationBackup(old, null).encode())
        withContext(Dispatchers.Main) { manager.importBackup(decoded) }
        show(manager)
        compose.onNodeWithContentDescription("Activate calibration").assertIsEnabled().performClick()
        compose.waitUntil(5000) { manager.state.value.active }
        assertEquals(listOf(point), CalibrationBackup.decode(manager.exportBackup()).saved!!.capture.samples)
        assertEquals(old.table!!.gains, manager.state.value.displayTable!!.gains)
    }
}
