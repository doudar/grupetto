package com.spop.poverlay.sensor.metrics

import org.junit.Assert.*
import org.junit.Test

class TreadMetricsDiagnosticTest {
    @Test fun recognizesNumericZeroAndKeepsOnlyTypesAndKnownUnits() {
        val event = mapOf(
            "account" to "private",
            "metrics_tread_map" to mapOf(
                "speed" to mapOf("current" to 0.0, "unit" to "MPH"),
                "incline" to mapOf("current" to 3.5f, "units" to "%"),
            ),
        )
        assertEquals(TreadFields("Double MPH", "Float %", 2), treadFields(event))
        assertNull(treadFields(mapOf("metrics_bike_map" to event)))
    }

    @Test fun doesNotUseTargetsOrCoerceStringsOrCopyVendorData() {
        val map = mapOf(
            "speed" to mapOf("current" to 1, "unit" to "private identifier"),
            "incline" to mapOf("target" to 9),
        )
        fun describe(values: Any) = treadFields(mapOf("metrics_tread_map" to values))
        assertEquals(TreadFields("Integer", "no current", 1), describe(map))
        assertEquals(TreadFields("missing", "no current", 0), describe(map - "speed"))
        assertEquals(TreadFields("non-finite", "non-numeric", 0), describe(mapOf(
            "speed" to mapOf("current" to Double.NaN), "incline" to mapOf("current" to "5"))))
    }
}
