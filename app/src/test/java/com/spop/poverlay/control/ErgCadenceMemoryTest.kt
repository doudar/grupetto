package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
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

    private fun rideTenths(tenths: Int, cadence: Float) = repeat(tenths) {
        now += 100
        history.addLast(now to level); while (history.size > 40) history.removeFirst()
        if (it % 2 == 0) control.acceptSample(BikeSample(watts(cadence), cadence, level, now))
        control.tick()
    }

    @Test fun laterEffortsLandOnTheLevelThatHeldAtTheEffortCadence() {
        // At 1.4 s, before the live cadence can re-plan the jump: the first effort is sized from the 92 rpm float and
        // lands heavy; later ones are sized from the 100 rpm held there and land where they hold.
        ride(2, 90f); assertEquals(1, cmd(0).result)
        target(165); ride(60, 92f)
        val landings = (1..5).map {
            target(355); rideTenths(14, 100f); val landed = level; rideTenths(286, 100f); val held = level
            target(165); ride(30, 92f); landed to held
        }
        assertTrue("first effort lands heavy: $landings", landings[0].first > landings[0].second)
        assertTrue("later efforts land where they hold: $landings", landings.drop(1).all { it.first == it.second })
    }

    @Test fun repeatsAtTheSameWattsWithDifferentCadencesLandWhereTheyHold() {
        // doudar's review of #119: workouts prescribe different cadences for repeats at the same %FTP, so the cadence
        // held at the target last time is no guide. Within the ramp and settle window the jump follows the live
        // cadence once it is steady: by 6 s each repeat sits on the level that holds it, faster or slower than the last.
        ride(2, 90f); assertEquals(1, cmd(0).result)
        target(165); ride(60, 92f)
        val reps = listOf(100f, 85f, 110f, 92f, 78f, 100f).map { c ->
            target(355); ride(6, c); val at6 = level; val w6 = watts(c); ride(24, c); val held = level
            target(165); ride(30, 92f)
            Triple(c, at6, held) to w6
        }
        assertTrue("repeats not on their holding level at 6 s (cadence, at 6 s, held): ${reps.map { it.first }}",
            reps.all { it.first.second == it.first.third })
        assertTrue("power at 6 s (W): ${reps.map { it.second }}", reps.all { abs(it.second - 355f) <= 15f })
    }

    @Test fun recoveriesAtTheSameWattsFollowTheCadenceTheRiderSettlesOn() {
        // The other direction: drops to the same recovery watts, the rider settling on a different cadence each time.
        ride(2, 90f); assertEquals(1, cmd(0).result)
        target(165); ride(60, 92f)
        val recoveries = listOf(92f, 78f, 100f, 85f).map { c ->
            target(330); ride(30, 95f)
            target(165); rideTenths(15, 95f); ride(5, c); val at6 = level; val w6 = watts(c); ride(24, c); val held = level
            Triple(c, at6, held) to w6
        }
        assertTrue("recoveries not on their holding level by 6.5 s (cadence, at 6.5 s, held): ${recoveries.map { it.first }}",
            recoveries.all { it.first.second == it.first.third })
        assertTrue("power at 6.5 s (W): ${recoveries.map { it.second }}", recoveries.all { abs(it.second - 165f) <= 10f })
    }
}
