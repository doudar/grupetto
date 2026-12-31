package com.spop.poverlay.sensor.metrics

import com.spop.poverlay.sensor.discovery.BikeTelemetrySample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BikeMetricsTest {
    private val bike = mapOf(
        "power" to mapOf("average" to 200, "current" to 175.5),
        "cadence" to mapOf("current" to 83),
        "resistance" to mapOf("current" to 42f),
    )

    @Test fun readsOnlyCurrentNumbersFromTheSameUpdate() {
        assertEquals(BikeTelemetrySample(175.5f, 83f, 42f), bikeMetrics(bike))
        for (key in bike.keys) {
            assertNull(bikeMetrics(bike - key))
            assertNull(bikeMetrics(bike + (key to mapOf("average" to 40))))
            for (invalid in listOf("42", -1, Double.NaN, Double.POSITIVE_INFINITY)) {
                assertNull(bikeMetrics(bike + (key to mapOf("current" to invalid))))
            }
        }
    }
}
