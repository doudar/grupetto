package com.spop.poverlay.overlay

import com.spop.poverlay.overlay.composables.powerZone
import com.spop.poverlay.overlay.composables.powerZoneChartBands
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
    fun chartColorChangesWhenDisplayedWattsRoundIntoTheNextZone() {
        val ftp = 201
        val bands = powerZoneChartBands(ftp)
        assertEquals(7, bands.size)

        for (watts in listOf(110, 150, 180, 211, 241, 301)) {
            assertEquals(powerZone(watts, ftp), bands.indexOfLast { watts + .49f >= it.lowerBound } + 1)
            assertEquals(powerZone(watts + 1, ftp), bands.indexOfLast { watts + .5f >= it.lowerBound } + 1)
        }
    }

    @Test
    fun samePowerFallsInDifferentZonesWhenFtpChanges() {
        assertEquals(4, powerZone(200, 200))
        assertEquals(2, powerZone(200, 300))
    }
}
