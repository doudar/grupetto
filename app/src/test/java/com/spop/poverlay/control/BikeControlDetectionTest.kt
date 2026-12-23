package com.spop.poverlay.control

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

@RunWith(Parameterized::class)
class BikeControlDetectionTest(private val peloton: Boolean, private val platform: String?,
    private val model: String, private val titan: Boolean, private val expected: Boolean) {
    @Test fun motorCapabilityIsIndependentOfTabletSensorRouting() {
        val controller = if (titan) org.afferfree.Machine.PLUS else null
        assertEquals(expected, supportsBikeControl(peloton, platform, model, controller))
    }
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0} {1} {2} titan={3} -> {4}")
        fun paths() = listOf(
            arrayOf(true, "titan", "PLTN-TTR01", false, true),
            arrayOf(true, " TITAN ", "PLTN-TTR01-2", false, true),
            arrayOf(true, null, "G700", false, true),
            arrayOf(true, "", "peloton-g700", false, true),
            arrayOf(true, null, "PLTN-ATR01", false, true),
            arrayOf(true, "unknown", "pltn-atr02", false, true),
            arrayOf(true, "prism", "PLTN-TTR01", false, false),
            arrayOf(true, "prism-l", "PLTN-TTR01-2", false, false),
            arrayOf(true, "caesar", "PLTN-TTR01", false, false),
            arrayOf(true, "aurora", "PLTN-ATR01", false, false),
            arrayOf(true, " AURORA-refresh ", "g700", true, false),
            arrayOf(true, "v1", "PLTN-PL01", false, false),
            arrayOf(true, "v1", "g700", false, false),
            arrayOf(true, " V1 ", "PLTN-ATR01", false, false),
            arrayOf(true, "titan", "g700", false, true),
            arrayOf(true, null, "PLTN-TTR01", false, false),
            arrayOf(true, "", "PLTN-TTR01", false, false),
            arrayOf(true, "unknown", "PLTN-TTR01", false, false),
            arrayOf(true, "titanium", "PLTN-TTR01", false, false),
            arrayOf(false, "titan", "PLTN-TTR01", false, false),
            arrayOf(false, null, "G700", false, false),
            arrayOf(false, null, "Emulator", false, false),
            // A Titan board on USB identifies a Bike+ when no platform is recorded.
            arrayOf(false, null, "Lenovo TB-X606F", true, true),
            arrayOf(false, "", "Pixel 8", true, true),
            arrayOf(true, null, "PLTN-TTR01", true, true),
            // A recorded platform still decides: a Tread or Row never gains control.
            arrayOf(true, "prism", "PLTN-TTR01", true, false),
            arrayOf(true, "caesar", "PLTN-TTR01", true, false),
            arrayOf(false, "prism", "Lenovo TB-X606F", true, false)
        )
    }
}
