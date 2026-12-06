package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/**
 * Re-planning a jump from the live cadence (review of #119), on a realistic bike and rider: the bike's reported level
 * moves toward the last write [motor] levels per 200 ms sample, its power trails the shown level by 0.4 s; the rider
 * reacts 0.3 s after a target change, moves to the new cadence over 1.5 s and wobbles ±2 rpm. Every ramp speed.
 */
class ErgReplanRealisticTest {
    private class Plant(val motor: Int = 2, rampRate: Int = 10, seed: Long = 7, val lagMs: Int = 400) {
        var now = 1000L; var commanded = 40; var shown = 40
        val history = ArrayDeque<Pair<Long, Int>>()
        val rnd = java.util.Random(seed)
        val control = BikeControl(true, { now }) { commanded = it; true }
        init { control.tune(control.state.value.shiftSize, control.state.value.gain, rampRate = rampRate) }
        fun power(c: Float) = PowerModel.seedWatts(history.lastOrNull { it.first <= now - lagMs }?.second ?: shown) * 0.985f * (c / 90f).pow(1.7f)
        fun target(w: Int) = control.procedure("ble:t", byteArrayOf(5, (w and 255).toByte(), (w shr 8).toByte()))
        /** Rides [ms] with cadence f(ms since the start of this call); returns (ms, watts) per sample. */
        fun ride(ms: Int, f: (Int) -> Float): List<Pair<Int, Float>> {
            val out = mutableListOf<Pair<Int, Float>>(); var t = 0
            while (t < ms) {
                now += 100; t += 100
                if (t % 200 == 0) {
                    shown = if (commanded > shown) minOf(commanded, shown + motor) else maxOf(commanded, shown - motor)
                    history.addLast(now to shown); while (history.size > 40) history.removeFirst()
                    val c = f(t) + (rnd.nextFloat() * 2 - 1) * 2f
                    val w = power(c)
                    control.acceptSample(BikeSample(w, c, shown, now)); out += t to w
                }
                control.tick()
            }
            return out
        }
        val erg get() = control.state.value.mode == ControlMode.Erg
    }

    private fun change(from: Float, to: Float): (Int) -> Float = { t ->
        when { t <= 300 -> from; t >= 1800 -> to; else -> from + (to - from) * (t - 300) / 1500f }
    }
    /** Mean |watts - target| between [fromMs] and [toMs] after the change. */
    private fun error(samples: List<Pair<Int, Float>>, target: Int, fromMs: Int = 4000, toMs: Int = 10_000) =
        samples.filter { it.first in fromMs..toMs }.map { abs(it.second - target) }.average()

    private fun start(p: Plant) {
        p.ride(2000) { 90f }; assertEquals(1, p.control.procedure("ble:t", byteArrayOf(0)).result)
        p.target(165); p.ride(60_000) { 92f }
    }

    @Test fun repeatsAtTheSameWattsWithDifferentCadences() {
        for (rate in listOf(3, 10, 20)) {
            val p = Plant(rampRate = rate); start(p)
            var cad = 92f
            val errors = listOf(100f, 85f, 110f, 92f, 78f, 100f).map { c ->
                p.target(355); val s = p.ride(30_000, change(cad, c)); cad = c
                p.target(165); p.ride(30_000, change(c, 92f)); cad = 92f
                assertTrue("stopped at ramp $rate/s, rep at $c rpm", p.erg)
                c to error(s, 355)
            }
            // Before re-planning: 35-81 W at 10-20 levels/s, 41-105 W at 3/s. The slow ramp still needs its seconds.
            val bound = if (rate == 3) 60.0 else 15.0
            assertTrue("ramp $rate/s, mean miss 4-10 s per rep (rpm, W): $errors", errors.all { it.second <= bound })
        }
    }

    @Test fun recoveriesAtTheSameWattsWithDifferentCadences() {
        for (rate in listOf(3, 10, 20)) {
            val p = Plant(rampRate = rate); start(p)
            val errors = listOf(92f, 70f, 100f, 78f).map { c ->
                p.target(330); p.ride(30_000, change(92f, 95f))
                p.target(165); val s = p.ride(30_000, change(95f, c))
                assertTrue("stopped at ramp $rate/s, recovery at $c rpm", p.erg)
                p.ride(10_000, change(c, 92f))
                c to error(s, 165)
            }
            // Before re-planning: 38-42 W at 10-20 levels/s, 54-61 W at 3/s when the rider changed cadence.
            val bound = if (rate == 3) 25.0 else 10.0
            assertTrue("ramp $rate/s, mean miss 4-10 s per recovery (rpm, W): $errors", errors.all { it.second <= bound })
        }
    }

    @Test fun repeatsAtTheCadenceHeldLastTimeStillLandWhereTheyHeld() {
        // Nov 21: 355 W efforts at 100 rpm from a 92 rpm float. Once 100 rpm has been held there, later jumps are sized
        // from it; the float before the change must not re-plan them heavy again.
        val p = Plant(); start(p)
        val errors = (1..5).map {
            p.target(355); val s = p.ride(30_000, change(92f, 100f))
            p.target(165); p.ride(30_000, change(100f, 92f))
            error(s, 355, 2000, 8000)
        }
        assertTrue("stopped", p.erg)
        // Same as before re-planning (5-7 W); the first rep, with no memory yet, improves from 47 to 19 W.
        assertTrue("later reps, mean miss 2-8 s (W): $errors", errors.drop(1).all { it <= 10.0 })
    }

    @Test fun aRecoveryRiddenAtTheEffortsCadenceIsReplannedOnceHeld() {
        // Dec 6: recoveries held at 92 rpm, then an 80 rpm effort whose recovery stayed at about 77 rpm. The drop was
        // sized from the remembered 92 rpm and landed 30-40 W light until the trim caught up 15 s later.
        for (rate in listOf(10, 20)) {
            val p = Plant(rampRate = rate); start(p)
            val errors = listOf(80f, 85f).map { c ->
                p.target(355); p.ride(30_000, change(92f, c))
                p.target(165); val s = p.ride(30_000, change(c, c - 2f))
                assertTrue("stopped at ramp $rate/s, recovery at $c rpm", p.erg)
                p.ride(10_000, change(c - 2f, 92f))
                c to error(s, 165, 7000, 15_000)
            }
            assertTrue("ramp $rate/s, mean miss 7-15 s per recovery (rpm, W): $errors", errors.all { it.second <= 10.0 })
        }
    }

    @Test fun aSmallNudgeWhileADropLandsKeepsTheJump() {
        // Dec 6 cooldown: 355 -> 149 W, then 148 W one second later and 1 W less every 6 s. The 148 W trimmed against
        // the power still falling from the effort and dipped to 109 W before a second jump climbed back.
        // The Bike+ reached the drop's level in 0.7 s, so the 148 W came after the ramp, during the settle, while the power
        // read 332 W: the load cell trailed the level by over a second.
        val p = Plant(motor = 6, rampRate = 20, lagMs = 1200); start(p)
        p.target(355); p.ride(30_000, change(92f, 100f))
        p.target(149); val s = p.ride(1000, change(100f, 92f)).toMutableList()
        var w = 148
        repeat(4) { p.target(w--); s += p.ride(6000) { 92f }.map { (t, x) -> t + 1000 + it * 6000 to x } }
        assertTrue("stopped", p.erg)
        val low = s.filter { it.first in 3000..20_000 }.minOf { it.second }
        assertTrue("lowest power 3-20 s: $low W", low >= 130f)
    }
}
