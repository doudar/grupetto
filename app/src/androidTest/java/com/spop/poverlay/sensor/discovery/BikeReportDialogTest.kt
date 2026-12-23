package com.spop.poverlay.sensor.discovery

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import com.spop.poverlay.GrupettoApplication
import com.spop.poverlay.UiTestDiagnostics
import com.spop.poverlay.overlay.OverlayService
import com.spop.poverlay.sensor.SensorSelection
import com.spop.poverlay.sensor.interfaces.EquipmentProvider
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import com.spop.poverlay.sensor.metrics.TreadMetricsResult
import com.spop.poverlay.ui.theme.PTONOverlayTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

class BikeReportDialogTest {
    private val compose = createComposeRule()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(compose).around(UiTestDiagnostics(compose))

    @Test fun auroraPhotoIncludesActionsCallbackOutcomeAndUsbOwnership() {
        val stock = "com.onepeloton.affernetservice"
        val service = InstalledBikeService(stock, "$stock.AffernetService", stock, 100, "3.6.2",
            true, true, null, true, true, listOf(ServiceAction("$stock.IAuroraInterface"),
                ServiceAction("$stock.ITreadInterface")), running = true)
        val inventory = BikeServiceInventory(listOf(service), emptyList())
        val result = TreadMetricsResult("No callbacks in 3 s · inconclusive")
        val sample = BikeReport("2026-12-23 12:00:00", EquipmentStatus.TreadPlus.message, false,
            device = listOf("Tablet" to "Peloton g700", "Hardware" to "G700 · mt8390",
                "Android" to "13 (API 33) · unlocked", "Build" to "TA.261209.A · 116",
                "Peloton UI" to "not detected", "Platform" to "aurora", "Detection" to "Tread+ · Aurora",
                "Selection" to "Prefer AfferFree", "Readings" to "No verified readings",
                "Reader" to "Diagnostics only", "USB access" to "Grupetto grants shown below"),
            checks = listOf("Affernet" to "3.6.2", "MetricsService" to "1.4.1598 · grant yes",
                "AfferFree app" to "0.3.3 · manages Affernet") + treadServiceChecks(inventory, result) +
                ("Inventory" to "3 related / 257 total · DUMP no · READ_LOGS no"),
            services = listOf(service.reportLine(treadPlus = true)),
            messages = listOf("USB FTDI 0403:6015 no grant, 0E8D:7961 no grant",
                "Callback Received · Aurora · 79 fields · raw speed 0 · raw incline 0", "Reader Keep the belt stopped."),
            details = "$stock.IAuroraInterface", treadPlus = true)
        compose.setContent { PTONOverlayTheme { GenerateReportButton { sample } } }
        compose.onNodeWithText("Generate Report").performClick()
        compose.onNodeWithText("Tread+ & tablet").assertIsDisplayed()
        assertFullyVisible(listOf(sample.status, "IAuroraInterface", "ITreadInterface", "1.4.1598 · grant yes",
            "speed.current", "incline.current", result.outcome, sample.messages.first().substringAfter(' '),
            sample.messages[1].substringAfter(' ')))
        assertTrue(sample.text().contains("$stock.IAuroraInterface"))
        assertFalse(sample.text().contains("Bike services"))
        compose.onNodeWithText("Copy details").performClick()
        compose.onNodeWithText("Copied").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
    }

    @Test fun prismReportUsesTheDedicatedReaderAndLeavesBikeDiscoveryAlone() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GrupettoApplication
        val before = app.bikeServiceDiscovery.state.value
        val report = runBlocking { app.generateBikeReport(null, "", SensorSelection.Tread) }
        assertEquals("Tread", report.machine)
        assertEquals("Tread · Prism", report.device.toMap()["Detection"])
        assertEquals("Dedicated reader", report.device.toMap()["Scan"])
        assertTrue("ITreadInterface" in report.checks.toMap())
        assertFalse("IAuroraInterface" in report.checks.toMap())
        assertFalse("SensorData" in report.checks.toMap())
        assertTrue(report.text().contains("Tread services"))
        assertFalse(report.text().contains("eligible readers"))
        assertFalse(report.text().contains("Bike services"))
        assertSame(before, app.bikeServiceDiscovery.state.value)
        compose.setContent { PTONOverlayTheme { GenerateReportButton { report } } }
        compose.onNodeWithText("Generate Report").performClick()
        compose.onNodeWithText("Tread report", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Tread & tablet").assertIsDisplayed()
        compose.onNodeWithText("ITreadInterface").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
    }

    @Test fun fallbackReportNeedsNoScanAndStaysStillUntilClosed() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GrupettoApplication
        val before = app.bikeServiceDiscovery.state.value
        val status = mutableStateOf(EquipmentStatus("Built-in AfferFree · Bike SensorData unavailable (component)",
            provider = EquipmentProvider.BuiltIn))
        var reads = 0
        compose.setContent {
            val current = status.value
            PTONOverlayTheme {
                GenerateReportButton {
                    reads++
                    app.generateBikeReport(current, "145 W · 88 rpm · 35%")
                }
            }
        }
        compose.onNodeWithText("Generate Report").assertIsDisplayed().performClick()
        compose.waitUntil(12_000) { compose.onAllNodesWithText("SensorData").fetchSemanticsNodes().isNotEmpty() }
        val original = status.value.message
        compose.runOnIdle { status.value = EquipmentStatus("Affernet connected", connected = true) }
        compose.onNodeWithText(original).assertIsDisplayed()
        compose.onNodeWithText("No verified readings").assertIsDisplayed()
        compose.onNodeWithText("MetricsService").assertIsDisplayed()
        compose.onNodeWithText(" · grant ", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Recent sensor log").assertIsDisplayed()
        assertTrue(OverlayService.reportVisible.value)
        compose.onNodeWithText("Close").performClick()
        compose.waitForIdle()
        assertFalse(OverlayService.reportVisible.value)
        assertSame(before, app.bikeServiceDiscovery.state.value)
        assertEquals(1, reads)
        compose.onNodeWithText("Generate Report").performClick()
        compose.waitUntil(12_000) { compose.onAllNodesWithText("Affernet connected").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("145 W · 88 rpm · 35%").assertIsDisplayed()
        assertEquals(2, reads)
    }

    @Test fun crowdedReportKeepsTheLastFailureAndKeyServiceChecksInView() {
        val sample = BikeReport(
            time = "2026-12-22 10:48:15",
            status = "Built-in AfferFree · Bike SensorData unavailable (component)",
            connected = false,
            device = listOf(
                "Tablet" to "Peloton G700 · g700",
                "Hardware" to "g700 · mt8188",
                "Android" to "13 (API 33) · unlocked",
                "Build" to "TA.260520.I · 13.15.2009",
                "Peloton UI" to "com.peloton.home · 2.8.3618",
                "Platform" to "v1",
                "Detection" to "BikeV1",
                "Selection" to "Automatic",
                "Readings" to "No verified readings",
                "USB" to "No devices detected",
                "Access" to "Sensor yes · AfferFree no",
                "Scan" to "Paused for reader",
            ),
            checks = listOf(
                "SensorData" to "2.8.3618 · component no · BIKE filter no",
                "Affernet" to "2.8.3618 · eligible readers 1 V1 · 0 SensorData",
                "MetricsService" to "Access denied · grant no · 2.8.3618",
                "AfferFree app" to "not visible · no endpoint",
                "Inventory" to "8 related / 257 total · DUMP no · READ_LOGS no",
            ),
            services = listOf(
                "service.SensorData/SensorService · disabled · BIKE · 2.8.3618",
                "affernetservice/AffernetService · accessible · V1/Bike+ · 2.8.3618",
                "workoutservices.app/MetricsService · denied · 2.8.3618",
                "service.SensorData/SerialService · private · 2.8.3618",
                "workoutservices.app/WorkoutService · accessible · 2.8.3618",
                "bike/BikeService · accessible · 2.8.3618",
                "home/WorkoutService · private · 2.8.3618",
                "home/SensorClientService · private · 2.8.3618",
            ),
            messages = listOf(
                "10:45:51 No accessible original Bike services",
                "10:45:52 Built-in AfferFree waiting · Bike SensorData unavailable (component)",
                "10:47:39 Affernet Bike connected",
                "10:47:46 Affernet Bike failed · telemetry timed out",
                "10:47:48 Built-in AfferFree waiting · Bike SensorData unavailable (component)",
            ),
            details = "fixture",
        )
        compose.setContent { PTONOverlayTheme { GenerateReportButton { sample } } }
        compose.onNodeWithText("Generate Report").performClick()
        val critical = listOf(sample.status, sample.services.first(), sample.checks.first().second,
            "MetricsService", "Access denied · grant no · 2.8.3618",
            sample.messages.last().substringAfter(' '))
        assertFullyVisible(critical)
        compose.onNodeWithText("10:47:48").assertIsDisplayed()
        compose.onNodeWithText("Copy details").assertIsDisplayed()
        compose.onNodeWithText("Close").assertIsDisplayed()
        assertTrue(sample.text().contains(sample.services.last()))
        assertTrue(sample.text().contains("MetricsService: Access denied · grant no · 2.8.3618"))
    }

    private fun assertFullyVisible(critical: List<String>) {
        for (text in critical) {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onAllNodesWithText(text).onLast().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            // Compare the actual line extents. The paragraph width may round up a fraction
            // of a pixel beyond the integer node width at non-default font scales.
            assertFalse("Ellipsized: $text", layout.isLineEllipsized(0))
            assertEquals(text, text.length, layout.getLineEnd(0))
            assertTrue("Clipped: $text", layout.getLineRight(0) <= layout.size.width + 1 &&
                layout.getLineBottom(0) <= layout.size.height + 1)
        }
    }
}
