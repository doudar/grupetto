package com.spop.poverlay.sensor

import android.content.Context
import android.provider.Settings
import com.spop.poverlay.control.supportsBikeControl
import com.spop.poverlay.sensor.interfaces.directMachine
import com.spop.poverlay.util.machineModelNumber
import com.spop.poverlay.util.readPelotonPlatform
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.afferfree.Machine

/**
 * Regression tests for the Bike+-misdetected-as-Tread bug: PLTN-TTR01 is the shared
 * Topaz *tablet* model shipped on Bike+ (TITAN), Tread (PRISM) and Row (CAESAR), so the
 * model string alone must never select the tread path.
 */
class DeviceSensorSelectionTest {
    @Test fun stockTitanParentUsesFlatIronVariantEvenWithoutUsbAccess() {
        val context = mockk<Context>(relaxed = true)
        mockkStatic(Settings.Global::class)
        try {
            every { Settings.Global.getString(context.contentResolver, "peloton_platform") } returns "titan"
            every { Settings.Global.getString(context.contentResolver, "peloton_platform_variant") } returns "flatiron"
            val platform = readPelotonPlatform(context)
            assertEquals("flatiron", platform)
            val direct = directMachine(platform) { error("Variant already identifies FlatIron") }
            assertEquals(Machine.FLATIRON, direct)
            assertEquals(SensorSelection.FlatIron, selectSensorForDevice(true, "G700", platform, direct))
            assertEquals(false, supportsBikeControl(true, platform, "G700", direct))
            every { Settings.Global.getString(context.contentResolver, "peloton_platform_variant") } throws SecurityException()
            assertEquals("titan", readPelotonPlatform(context))
        } finally {
            unmockkStatic(Settings.Global::class)
        }
    }

    @Test fun dedicatedControllersOverrideUnknownAndPreventBikePlusControl() {
        val cases = mapOf(0xa004 to SensorSelection.Tread, 0xa006 to SensorSelection.Caesar,
            0xa007 to SensorSelection.V3, 0xa008 to SensorSelection.TreadPlus, 0xa00b to SensorSelection.FlatIron,
            0xa00d to SensorSelection.Phoenix, 0xa00e to SensorSelection.Tread, 0xc008 to SensorSelection.Unsupported)
        for ((pid, expected) in cases) {
            for (setting in listOf(null, " Unknown ", "other")) {
                val direct = directMachine(setting) { Machine.usb(0x317e, pid) }
                val selection = selectSensorForDevice(true, "G700", setting, direct)
                assertEquals(expected, selection)
                assertEquals(false, selection.acceptsBikeProfile)
                assertEquals(false, supportsBikeControl(true, setting, "G700", direct))
                if (expected.diagnostic != null) assertEquals(expected, selection.nativeReader(true))
            }
        }
        val flat = directMachine("titan") { Machine.usb(0x317e, 0xa00b) }
        assertEquals(SensorSelection.FlatIron, selectSensorForDevice(true, "G700", "titan", flat))
        assertEquals("Peloton FlatIron", machineModelNumber(true, "G700", "titan", flat))
        assertEquals(false, supportsBikeControl(true, "titan", "G700", flat))
        assertEquals(true, supportsBikeControl(true, "titan", "G700", Machine.PLUS))
    }

    @Test fun auroraOverridesSharedTabletsInBothReaderModes() {
        for (model in listOf("g700", "PLTN-ATR01", "PLTN-TTR01", "unknown")) {
            for (platform in listOf("aurora", " AURORA ", "Aurora-refresh")) {
                val selection = selectSensorForDevice(true, model, platform)
                assertEquals(SensorSelection.TreadPlus, selection)
                assertEquals(selection, selection.nativeReader(false))
                assertEquals(selection, selection.nativeReader(true))
                assertEquals(SensorSelection.Dummy, selectSensorForDevice(false, model, platform))
            }
        }
        assertNull(selectSensorForDevice(true, "g700", "v1").nativeReader(true))
        assertNull(selectSensorForDevice(true, "PLTN-TTR01", "prism").nativeReader(true))
        for (other in listOf("auroral", "xaurora", "", null)) {
            assertEquals(SensorSelection.BikePlus, selectSensorForDevice(true, "g700", other))
        }
    }

    private val bikeModels = mapOf(
        "PLTN-RB1VQ" to SensorSelection.BikeV1,
        "PLTN-RB1VO" to SensorSelection.BikeV1,
        "PLTN-TTR01" to SensorSelection.BikePlus,
        "PLTN-TTR01-2" to SensorSelection.BikePlus,
        "G700" to SensorSelection.BikePlus,
        "g700-cross" to SensorSelection.BikePlus,
        "PLTN-ATR01" to SensorSelection.BikePlus,
        "pltn-atr99" to SensorSelection.BikePlus
    )

    @Test
    fun `g700 on the original bike uses the v1 readers only with an explicit v1 platform`() {
        for (model in listOf("g700", "G700", "PLTN-ATR01")) {
            assertEquals(model, SensorSelection.BikeV1, selectSensorForDevice(true, model, "v1"))
            assertEquals(model, SensorSelection.BikeV1, selectSensorForDevice(true, model, " V1 "))
            assertEquals(model, SensorSelection.BikePlus, selectSensorForDevice(true, model, "titan"))
            assertEquals(model, SensorSelection.BikePlus, selectSensorForDevice(true, model, null))
            assertEquals(model, SensorSelection.Tread, selectSensorForDevice(true, model, "prism"))
            assertEquals(model, SensorSelection.Dummy, selectSensorForDevice(false, model, "v1"))
        }
    }

    @Test
    fun `bike plus on the shared topaz tablet selects bike plus not tread`() {
        assertEquals(
            SensorSelection.BikePlus,
            selectSensorForDevice(true, model = "PLTN-TTR01", platform = "titan")
        )
        assertEquals(
            SensorSelection.BikePlus,
            selectSensorForDevice(true, model = "PLTN-TTR01-2", platform = "titan")
        )
    }

    @Test
    fun `tread selects tread`() {
        assertEquals(
            SensorSelection.Tread,
            selectSensorForDevice(true, model = "PLTN-TTR01", platform = "prism")
        )
        assertEquals(
            SensorSelection.Tread,
            selectSensorForDevice(true, model = "PLTN-TTR01", platform = "prism-l")
        )
    }

    @Test
    fun `controller families beat the tablet model and suppress saved bike profiles`() {
        val matrix = listOf(
            Triple("caesar", 0xa006, SensorSelection.Caesar),
            Triple(" AURORA-refresh ", 0xa008, SensorSelection.TreadPlus),
            Triple("V3", 0xa007, SensorSelection.V3),
            Triple("FlatIron", 0xa00b, SensorSelection.FlatIron),
            Triple("PHOENIX", 0xa00d, SensorSelection.Phoenix),
            Triple("prism-l", 0xa00e, SensorSelection.Tread),
            Triple("prism-b", 0xa00f, SensorSelection.Tread),
            Triple("caesar-fake", 0xa00c, SensorSelection.Unsupported),
        )
        for (model in listOf("PLTN-TTR01", "G700", "PLTN-ATR01", "PLTN-RB1VQ")) {
            for ((platform, pid, selection) in matrix) {
                assertEquals(selection, selectSensorForDevice(true, model, platform, Machine.BIKE))
                assertEquals(selection, selectSensorForDevice(true, model, null, Machine.usb(0x317e, pid)))
                assertEquals(false, selection.acceptsBikeProfile)
                if (selection.diagnostic != null) assertEquals(selection, selection.nativeReader(true))
                assertEquals(false, com.spop.poverlay.control.supportsBikeControl(true, platform, model))
            }
        }
    }

    @Test
    fun `missing or unrecognized platform preserves every bike model route`() {
        for ((model, expected) in bikeModels) {
            for (platform in listOf(null, "", "   ", "unknown", "prismatic", "notprism")) {
                assertEquals(
                    "model=$model platform=$platform",
                    expected,
                    selectSensorForDevice(true, model, platform)
                )
            }
        }
    }

    @Test
    fun `unreadable platform setting preserves every bike model route`() {
        val context = mockk<Context>(relaxed = true)
        mockkStatic(Settings.Global::class)
        try {
            every {
                Settings.Global.getString(context.contentResolver, "peloton_platform")
            } throws SecurityException("Platform setting unavailable")
            every {
                Settings.Global.getString(context.contentResolver, "peloton_platform_variant")
            } throws SecurityException("Variant setting unavailable")

            val platform = readPelotonPlatform(context)
            assertNull(platform)
            for ((model, expected) in bikeModels) {
                assertEquals(model, expected, selectSensorForDevice(true, model, platform))
            }
        } finally {
            unmockkStatic(Settings.Global::class)
        }
    }

    @Test
    fun `bike gen 1 is unchanged`() {
        for (model in listOf("PLTN-RB1VQ", "PLTN-RB1VO")) {
            assertEquals(model, SensorSelection.BikeV1, selectSensorForDevice(true, model, "v1"))
        }
    }

    @Test
    fun `unknown peloton model retains legacy bike fallback`() {
        for (model in listOf("", "unknown")) {
            assertEquals(model, SensorSelection.BikeV1, selectSensorForDevice(true, model, null))
        }
    }

    @Test
    fun `off peloton selects dummy regardless of platform`() {
        for (model in bikeModels.keys) {
            for (platform in listOf(null, "v1", "titan", "prism")) {
                assertEquals(
                    "model=$model platform=$platform",
                    SensorSelection.Dummy,
                    selectSensorForDevice(false, model, platform)
                )
            }
        }
    }
}
