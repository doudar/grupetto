package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

/**
 * A rise to a target the rider has held before is sized from the cadence held there, not from the float before it.
 * Nov 21: 362 W efforts ridden at 100 rpm from a 92 rpm float; every jump was sized from 92 rpm and landed a level
 * heavy (56 where 55 held).
 */
class ErgCadenceMemoryTest {
    private var now = 1000L
    private var level = 40
    private val history = ArrayDeque<Pair<Long, Int>>()
    private val control = BikeControl(true, { now }) { level = it; true }

    /** A bike a little off the controller model, its power reading trailing the level by 0.4 s. */
    private fun watts(cadence: Float): Float {
        val shown = history.lastOrNull { it.first <= now - 400 }?.second ?: level
        return PowerModel.seedWatts(shown) * 0.985f * (cadence / 90f).pow(1.7f)
    }
    private fun cmd(vararg b: Int) = control.procedure("ble:t", b.map { it.toByte() }.toByteArray())
    private fun target(w: Int) = cmd(5, w and 255, w shr 8)
    private fun ride(seconds: Int, cadence: Float) = repeat(seconds * 10) { i ->
        now += 100
        history.addLast(now to level); while (history.size > 40) history.removeFirst()
        if (i % 2 == 0) control.acceptSample(BikeSample(watts(cadence), cadence, level, now))
        control.tick()
    }

    @Test fun laterEffortsLandOnTheLevelThatHeldAtTheEffortCadence() {
        ride(2, 90f); assertEquals(1, cmd(0).result)
        target(165); ride(60, 92f)
        val landings = (1..5).map {
            target(355); ride(3, 100f); val landed = level; ride(27, 100f); val held = level
            target(165); ride(30, 92f); landed to held
        }
        assertTrue("first effort lands heavy: $landings", landings[0].first > landings[0].second)
        assertTrue("later efforts land where they hold: $landings", landings.drop(1).all { it.first == it.second })
    }
}
