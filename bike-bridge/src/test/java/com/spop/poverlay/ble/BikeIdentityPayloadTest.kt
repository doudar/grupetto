package com.spop.poverlay.ble

import com.spop.poverlay.util.GenericModelNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BikeIdentityPayloadTest {
    @Test
    fun encodesAndDecodesIdentityAndCapabilitiesRoundTrip() {
        val features = BikeIdentityCapabilities.FEATURE_FTMS or
            BikeIdentityCapabilities.FEATURE_WATCH_HR_IN or
            BikeIdentityCapabilities.FEATURE_RIDE_LIFECYCLE or
            BikeIdentityCapabilities.FEATURE_ARBITER
        val bytes = encodeBikeIdentityPayload(
            featureBits = features,
            hubEpoch = 0x12345678,
            bikeId = "TITAN-4F2A",
        )
        val decoded = decodeBikeIdentityPayload(bytes)!!
        assertEquals(2, decoded.protocolVersion)
        assertEquals(features, decoded.featureBits)
        assertEquals(0x12345678, decoded.hubEpoch)
        assertEquals("TITAN-4F2A", decoded.bikeId)
    }

    @Test
    fun truncatesOversizedBikeIdAndRejectsTruncatedPayloads() {
        val longId = "A".repeat(100)
        val bytes = encodeBikeIdentityPayload(
            featureBits = BikeIdentityCapabilities.FEATURE_FTMS,
            hubEpoch = 7,
            bikeId = longId,
        )
        val decoded = decodeBikeIdentityPayload(bytes)!!
        assertEquals(BikeIdentityCapabilities.MAX_BIKE_ID_BYTES, decoded.bikeId.length)
        assertNull(decodeBikeIdentityPayload(bytes.copyOf(7)))
        assertNull(decodeBikeIdentityPayload(bytes.copyOf(bytes.size - 1)))
        assertNull(decodeBikeIdentityPayload(null))
    }

    @Test
    fun standardBikeBleNameNormalizesEveryMachineWithin16ByteScanBudget() {
        val expected = mapOf(
            "Peloton Bike+" to "Peloton Bike+",
            "Peloton Bike" to "Peloton Bike",
            "Peloton Tread" to "Peloton Tread",
            "Peloton Tread+" to "Peloton Tread+",
            "Peloton Row" to "Peloton Row",
            "Peloton FlatIron" to "Peloton FlatIron",
            "Peloton Phoenix" to "Peloton Phoenix",
            "Peloton Cross Trainer" to "Peloton G700",
            GenericModelNumber to "Peloton Bridge",
            "" to "Peloton Bridge",
        )
        expected.forEach { (model, want) ->
            val got = standardBikeBleName(model)
            assertEquals("model=$model", want, got)
            assertTrue(
                "BLE scan-response name '$got' exceeds 16 UTF-8 bytes",
                got.toByteArray(Charsets.UTF_8).size <= BikeIdentityCapabilities.MAX_BLE_ADVERTISED_NAME_BYTES,
            )
        }
    }

    @Test
    fun stableHardwareSerialIsDeterministicAcrossAppsAndCaseInsensitive() {
        val first = stableHardwareSerial("PLTN-FRAME-001")
        val second = stableHardwareSerial("  pltn-frame-001 ")
        assertNotNull(first)
        assertEquals(first, second)
        assertEquals(4, first!!.length)
        assertTrue(first.all { it in '0'..'9' || it in 'A'..'F' })
        assertNull(stableHardwareSerial("   "))
        assertNull(stableHardwareSerial(null))
    }

    @Test
    fun clampUtf8BytesRespectsMultiByteAndSurrogatePairBoundaries() {
        // Five 4-byte bicycle emojis = 20 UTF-8 bytes; clamping to 16 bytes yields exactly 4 emojis.
        val clamped = clampUtf8Bytes("🚴🚴🚴🚴🚴", BikeIdentityCapabilities.MAX_BLE_ADVERTISED_NAME_BYTES)
        assertEquals("🚴🚴🚴🚴", clamped)
        assertEquals(16, clamped.toByteArray(Charsets.UTF_8).size)
        // Clamping to 15 bytes drops the 4th emoji cleanly instead of splitting a surrogate pair.
        val clamped15 = clampUtf8Bytes("🚴🚴🚴🚴🚴", 15)
        assertEquals("🚴🚴🚴", clamped15)
        assertEquals(12, clamped15.toByteArray(Charsets.UTF_8).size)
    }
}
