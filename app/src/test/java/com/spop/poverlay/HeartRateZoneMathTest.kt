package com.spop.poverlay

import org.junit.Assert.assertEquals
import org.junit.Test

class HeartRateZoneMathTest {
    private val defaults = listOf<Int?>(108, 126, 144, 162)

    @Test
    fun `changing one boundary recalculates all the others at 60 70 80 90 percent`() {
        // 133 at 70% is a max of 190: 114, 133, 152, 171.
        assertEquals(listOf<Int?>(114, 133, 152, 171), fillZoneBoundaries(defaults, listOf(108, 133, 144, 162), 1))
    }

    @Test
    fun `boxes typed by hand are recalculated too`() {
        assertEquals(listOf<Int?>(114, 133, 152, 171), fillZoneBoundaries(listOf(90, 126, 150, 175), listOf(90, 133, 150, 175), 1))
    }

    @Test
    fun `blank boxes are filled in`() {
        val none = listOf<Int?>(null, null, null, null)
        assertEquals(defaults, fillZoneBoundaries(none, listOf(null, null, null, 162), 3))
    }

    @Test
    fun `tapping a box without changing it recalculates nothing`() {
        val filled = fillZoneBoundaries(defaults, listOf(108, 126, 144, 160), 3)
        assertEquals(listOf<Int?>(107, 124, 142, 160), filled)
        assertEquals(filled, fillZoneBoundaries(filled, filled, 0))
    }

    @Test
    fun `a blank or zero boundary changes nothing`() {
        assertEquals(listOf<Int?>(null, 126, 144, 162), fillZoneBoundaries(defaults, listOf(null, 126, 144, 162), 0))
        assertEquals(listOf<Int?>(0, 126, 144, 162), fillZoneBoundaries(defaults, listOf(0, 126, 144, 162), 0))
    }

    @Test
    fun `wrong sized lists are returned unchanged`() {
        val short = listOf<Int?>(126)
        assertEquals(short, fillZoneBoundaries(short, short, 0))
    }
}
