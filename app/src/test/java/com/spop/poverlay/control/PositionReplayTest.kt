package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test

/**
 * Offline experiment only. No device, writer, packet encoder, travel limits or resistance mapping.
 * These sample ages and deadlines are test inputs, not a validated control policy.
 */
class PositionReplayTest {
    private fun exactSteps(counts: Int): Int? = if (counts >= 0 && counts % 8 == 0) counts / 8 else null
    private fun reportedCounts(steps: Int): Int? =
        if (steps in 0..Int.MAX_VALUE / 8) steps * 8 else null

    private data class Expectation(val owner: AfferFreeClient, val baseline: BikeSample, val counts: Int,
                                   val started: Long)
    private var pending: Expectation? = null
    private val rider = AfferFreeClient(7)
    private val first = BikeSample(165f, 80f, 35, 1000, actualResistance = 34, motorPosition = 2096)

    private fun expect(owner: AfferFreeClient, sample: BikeSample, counts: Int, now: Long): Boolean {
        if (pending != null || owner !== rider || sample.motorPosition == null ||
            sample.targetWatts != null || (sample.powerMode ?: 0) != 0 || now - sample.timestamp !in 0..500 ||
            exactSteps(counts) == null || sample.motorPosition == counts) return false
        pending = Expectation(owner, sample, counts, now)
        return true
    }

    private fun observe(owner: AfferFreeClient, sample: BikeSample?, now: Long): Boolean {
        val check = pending ?: return false
        if (owner !== check.owner || sample?.motorPosition == null || now - check.started !in 0..1500 ||
            now - sample.timestamp !in 0..500 || sample.targetResistance != check.baseline.targetResistance ||
            (sample.powerMode ?: 0) != 0 || sample.targetWatts != null) {
            pending = null
            return false
        }
        if (sample.timestamp <= check.started || sample.motorPosition != check.counts) return false
        pending = null
        return true
    }

    @Test fun gridRoundTripsExactlyWithoutRoundingOrOverflow() {
        for (step in 0..1000) {
            val counts = checkNotNull(reportedCounts(step))
            assertEquals(step * 8, counts)
            assertEquals(step, exactSteps(counts))
            for (offGrid in 1..7) assertNull(exactSteps(counts + offGrid))
        }
        assertNull(exactSteps(-8))
        assertNull(reportedCounts(-1))
        assertNull(reportedCounts(Int.MAX_VALUE / 8 + 1))
    }

    @Test fun onlyANewPositionEchoCanConfirmAnObservedFractionalChange() {
        assertFalse(expect(AfferFreeClient(7), first, 2104, 1001))
        assertFalse(expect(rider, first, 2104, 999))
        assertFalse(expect(rider, first, 2104, 1501))
        assertFalse(expect(rider, first, 2105, 1001))
        assertFalse(expect(rider, first.copy(motorPosition = null), 2104, 1001))
        assertTrue(expect(rider, first, 2104, 1001))
        assertFalse(expect(rider, first, 2112, 1002))
        assertFalse(observe(rider, first.copy(motorPosition = 2104), 1002))
        assertFalse(observe(rider, first.copy(timestamp = 1050, actualResistance = 35), 1050))
        assertTrue(observe(rider, first.copy(timestamp = 1100, motorPosition = 2104), 1100))
        assertNull(pending)
    }

    @Test fun overrideLossTimeoutOrReplacementDiscardsTheExpectation() {
        val echo = first.copy(timestamp = 1200, motorPosition = 2104)
        for (sample in listOf(null, echo.copy(resistance = 34), echo.copy(motorPosition = null),
                echo.copy(powerMode = 1), echo.copy(timestamp = 599), echo.copy(timestamp = 1300))) {
            assertTrue(expect(rider, first, 2104, 1001))
            assertFalse(observe(rider, sample, 1200))
            assertNull(pending)
            assertFalse(observe(rider, echo, 1201))
        }
        assertTrue(expect(rider, first, 2104, 1001))
        assertFalse(observe(AfferFreeClient(7), echo, 1200))
        assertNull(pending)
        assertTrue(expect(rider, first, 2104, 1001))
        assertFalse(observe(rider, echo.copy(timestamp = 2502), 2502))
        assertNull(pending)
    }
}
