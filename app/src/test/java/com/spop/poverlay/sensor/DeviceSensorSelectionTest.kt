package com.spop.poverlay.sensor

import android.content.Context
import android.provider.Settings
import com.spop.poverlay.util.readPelotonPlatform
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression tests for the Bike+-misdetected-as-Tread bug: PLTN-TTR01 is the shared
 * Topaz *tablet* model shipped on Bike+ (TITAN), Tread (PRISM) and Row (CAESAR), so the
 * model string alone must never select the tread path.
 */
class DeviceSensorSelectionTest {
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
    fun `row does not select tread`() {
        assertEquals(
            SensorSelection.BikePlus,
            selectSensorForDevice(true, model = "PLTN-TTR01", platform = "caesar")
        )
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
