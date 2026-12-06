package com.spop.poverlay.overlay

import com.spop.poverlay.overlay.composables.powerZone
import org.junit.Assert.assertEquals
import org.junit.Test

class PowerZoneTest {
    @Test
    fun zoneChangesAtFirstWattAboveEachThreshold() {
        val ftp = 200
        val upperWatts = listOf(110, 150, 180, 210, 240, 300)

        assertEquals(1, powerZone(0, ftp))
        upperWatts.forEachIndexed { index, watts ->
            assertEquals(index + 1, powerZone(watts, ftp))
            assertEquals(index + 2, powerZone(watts + 1, ftp))
        }
    }

    @Test
    fun fractionalThresholdHasNoGap() {
        assertEquals(3, powerZone(180, 201))
        assertEquals(4, powerZone(181, 201))
    }

    @Test
    fun samePowerFallsInDifferentZonesWhenFtpChanges() {
        assertEquals(4, powerZone(200, 200))
        assertEquals(2, powerZone(200, 300))
    }
}
