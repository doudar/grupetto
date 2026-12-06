package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

/**
 * Nov 21 (Grassy Ridge -3): 30-s efforts at 362 W that landed ~23 W off hunted 52<->57 levels (322-413 W)
 * while cadence held 97-103 rpm. The trim moved levels per watt of error, and a level is ~13 W at 362 W
 * against ~6 W at 165 W, so with the bike's power reporting ~0.4 s late the loop overshot at effort power.
 */
class ErgHuntTest {
    private var now = 1000L
    private var level = 40
    private val history = ArrayDeque<Pair<Long, Int>>()
    private val control = BikeControl(true, { now }) { level = it; true }

    /** Real bike a little off the controller model (efforts land ~+23 W, as on Nov 21); its power reading trails the level by 0.4 s (matches the Nov 21 hunting: ~20 moves, sd ~30 W). */
    private fun watts(cadence: Float): Float {
        val shown = history.lastOrNull { it.first <= now - 400 }?.second ?: level
        return PowerModel.seedWatts(shown) * 0.985f * (cadence / 90f).pow(1.7f)
    }
    private fun cmd(vararg b: Int) = control.procedure("ble:t", b.map { it.toByte() }.toByteArray())
    private fun target(w: Int) = cmd(5, w and 255, w shr 8)

    /** Rides [seconds] and returns (level moves, lowest power) for seconds 5..28 after the start. */
    private fun ride(seconds: Int, cadence: Float): Pair<Int, Float> {
        val p = mutableListOf<Float>(); var moves = 0; var last = level
        repeat(seconds * 10) { i ->
            now += 100
            history.addLast(now to level); while (history.size > 40) history.removeFirst()
            if (i % 2 == 0) control.acceptSample(BikeSample(watts(cadence), cadence, level, now))
            control.tick()
            if (i in 50 until 280) { p += watts(cadence); if (level != last) moves++ }
            last = level
        }
        return moves to (p.minOrNull() ?: 0f)
    }

    @Test fun effortThatLandsHighSettlesWithoutHunting() {
        ride(2, 90f); assertEquals(1, cmd(0).result)
        target(165); ride(60, 90f)
        val worst = (1..6).map { target(362); val r = ride(30, 100f); target(165); ride(30, 92f); r }
        // Old trim: 13 moves and a dip to 307 W after landing at 405 W. Now it walks straight down to the target.
        // The first effort lands ~60 W high on an unlearned model: one step past the target, then back (old: 22 moves).
        assertTrue("first effort hunted (moves, lowest W): $worst", worst[0].first <= 8 && worst[0].second >= 330f)
        assertTrue("hunting at 362 W (moves, lowest W): $worst", worst.drop(1).all { it.first <= 4 && it.second >= 340f })
    }

    /** A bike whose levels 42/43/44 give 155/164/172 W at 90 rpm (Nov 29 after the Pause), reading 0.4 s late. */
    private fun nov29Watts(cadence: Float): Float {
        val shown = history.lastOrNull { it.first <= now - 400 }?.second ?: level
        val at90 = when (shown) { 42 -> 155f; 43 -> 164f; 44 -> 172f; else -> PowerModel.seedWatts(shown) * 1.03f }
        return at90 * (cadence / 90f).pow(1.7f)
    }

    /** Rides [seconds] on [bike]; returns the level moves in it. */
    private fun rideOn(seconds: Int, cadence: Float, bike: (Float) -> Float): Int {
        var moves = 0; var last = level
        repeat(seconds * 10) { i ->
            now += 100
            history.addLast(now to level); while (history.size > 40) history.removeFirst()
            if (i % 2 == 0) control.acceptSample(BikeSample(bike(cadence), cadence, level, now))
            control.tick()
            if (level != last) moves++
            last = level
        }
        return moves
    }

    @Test fun holdAt165OnAnUnevenlyLearnedMapSettlesOnTheMiddleLevel() {
        // Nov 29: the model had learned 43 high (172 W) and 44 barely above it, so the hold band and trim gain at
        // 43/44 were sized for ~1-3 W per level. The trim went 42->43->44 within a second and back, every ~15 s,
        // 153-174 W for two minutes, never resting on 43 (164 W).
        control.powerModel.learn(42, 155f, 90f); control.powerModel.learn(43, 172f, 90f); control.powerModel.learn(44, 174f, 90f)
        level = 44
        rideOn(2, 90f, ::nov29Watts); assertEquals(1, cmd(0).result)
        target(165)
        rideOn(20, 90f, ::nov29Watts)
        val moves = rideOn(120, 90f, ::nov29Watts)
        assertEquals("settled level", 43, level)
        assertTrue("hunting at 165 W: $moves moves in 2 min", moves <= 2)
    }

    @Test fun aTargetBetweenTwoLevelsTakesTheCloserOne() {
        // Nov 29 last effort: 390 W at 103 rpm. Level 55 gave ~381 W, 56 about 397; a learned slope of ~22 W/level
        // made the hold band ~11 W, so 9-11 W short sat inside it at 55 for 40 s.
        control.powerModel.learn(55, 381f / (103f / 90f).pow(1.7f), 90f)
        control.powerModel.learn(56, 403f / (103f / 90f).pow(1.7f), 90f)
        level = 55
        rideOn(10, 103f) { c -> PowerModel.seedWatts(history.lastOrNull { it.first <= now - 400 }?.second ?: level) * 1.005f * (c / 90f).pow(1.7f) }
        assertEquals(1, cmd(0).result)
        target(390)
        rideOn(15, 103f) { c -> PowerModel.seedWatts(history.lastOrNull { it.first <= now - 400 }?.second ?: level) * 1.005f * (c / 90f).pow(1.7f) }
        assertEquals("level after 15 s at 390 W", 56, level)
    }

    @Test fun externalMeterDropDoesNotRunOnPastTheTarget() {
        // with an external meter every target change is trimmed (no modeled jump). Snapping the
        // requested level on every trim write halved the integral each further level cost: 362 -> 165 W ran down at
        // 5 levels/s to level 34 (89 W), then back up past the target to 46. Unsnapped it turns at 39 and walks to 44.
        val bike = { c: Float -> PowerModel.seedWatts(history.lastOrNull { it.first <= now - 400 }?.second ?: level) * (c / 90f).pow(1.7f) }
        val metered = { c: Float -> bike(c).also { control.useExternalPower(com.spop.poverlay.sensor.power.ExternalPowerReading(it.toInt(), now, "a")) } }
        rideOn(2, 90f, metered); assertEquals(1, cmd(0).result)
        target(165); rideOn(60, 90f, metered)
        target(362); rideOn(30, 95f, metered)
        // A miss read on the way past a level is not remembered: it once held the overshoot at 60 against 57.
        assertEquals("362 W at 95 rpm", 362f, bike(95f), 8f)
        target(165)
        var lowest = level; var lowestAt = 0; val levels = mutableListOf<Int>(); val movedAt = mutableListOf<Long>()
        repeat(300) { i ->
            val before = level
            now += 100
            history.addLast(now to level); while (history.size > 40) history.removeFirst()
            if (i % 2 == 0) control.acceptSample(BikeSample(metered(90f), 90f, level, now))
            control.tick()
            if (level != before) movedAt += now
            levels += level
            if (level < lowest) { lowest = level; lowestAt = i }
        }
        assertEquals(ControlMode.Erg, control.state.value.mode)
        assertTrue("ran on past the target: lowest level $lowest, settled $level", lowest >= level - 5)
        assertTrue("came back past the target: ${levels.drop(lowestAt).maxOrNull()} over $level", levels.drop(lowestAt).all { it <= level })
        // RESISTANCE_RATE: ten levels take 3.3 s (snapped on every write they took 2 s).
        assertTrue("trim faster than 3 levels/s: ten levels in ${movedAt[10] - movedAt[0]} ms", movedAt[10] - movedAt[0] >= 3000)
    }

    @Test fun aMissReadBeforeTheLevelSettledDoesNotBlockTheWayBack() {
        // Review of #118: with an external meter and a 0.4 s report lag at a steady 90 rpm, 150 -> 190 W
        // reaches 46 (189.6 W) while the filtered reading still shows a ~10.7 W miss from the levels below. The trim
        // stepped on to 47 (200.5 W), remembered that stale miss at 46, and the step-back guard then held 47 for up to
        // 60 s because 47's real 10 W miss was smaller. Only a miss read after settling at a level may block a return.
        val bike = { c: Float -> PowerModel.seedWatts(history.lastOrNull { it.first <= now - 400 }?.second ?: level) * (c / 90f).pow(1.7f) }
        val metered = { c: Float -> bike(c).also { control.useExternalPower(com.spop.poverlay.sensor.power.ExternalPowerReading(it.toInt(), now, "a")) } }
        rideOn(2, 90f, metered); assertEquals(1, cmd(0).result)
        target(150); rideOn(60, 90f, metered)
        target(190); rideOn(20, 90f, metered)
        var secondsAt47 = 0
        repeat(40) { rideOn(1, 90f, metered); if (level == 47) secondsAt47++ }
        assertEquals("settled level 20-60 s after 150 -> 190 W", 46, level)
        assertTrue("held at 47 (200.5 W) for $secondsAt47 s of 40", secondsAt47 <= 3)
    }

    @Test fun aRealStepBiggerThanTheSeedSlopeDoesNotFlipBetweenItsTwoLevels() {
        // a bike whose step from 42 to 43 is 14 W (150 -> 164 W) where the seed says 9.3. With
        // the target between them (157 W) both levels miss by 7 W, outside the 4.7 W band: 42<->43 every ~6 s.
        val bike = { c: Float ->
            val shown = history.lastOrNull { it.first <= now - 400 }?.second ?: level
            (PowerModel.seedWatts(shown) + if (shown >= 43) 5f else 0f) * (c / 90f).pow(1.7f)
        }
        rideOn(2, 90f, bike); assertEquals(1, cmd(0).result)
        target(157); rideOn(60, 90f, bike)
        val moves = rideOn(120, 90f, bike)
        assertTrue("on one of the two levels: $level", level == 42 || level == 43)
        assertTrue("flipping between 42 and 43: $moves moves in 2 min", moves <= 4)
    }

    @Test fun bikesWithUnevenLevelsHoldWithoutHunting() {
        // bikes whose levels run up to 4 W off the seed curve (the bias the seed fit itself
        // shows), each at its own target and cadence. Before the reversal check about 1 in 15 hunted.
        val random = java.util.Random(7)
        val hunting = (1..60).mapNotNull { run ->
            val ride = ErgHuntTest()
            val bias = FloatArray(101) { random.nextFloat() * 8f - 4f }
            val watts = 120 + random.nextInt(280); val cadence = 80f + random.nextInt(25)
            val bike = { c: Float -> (PowerModel.seedWatts(ride.history.lastOrNull { it.first <= ride.now - 400 }?.second ?: ride.level) +
                bias[ride.history.lastOrNull { it.first <= ride.now - 400 }?.second ?: ride.level]) * (c / 90f).pow(1.7f) }
            ride.rideOn(2, cadence, bike); ride.cmd(0)
            ride.target(150); ride.rideOn(30, cadence, bike)
            ride.target(watts); ride.rideOn(60, cadence, bike)
            val moves = ride.rideOn(120, cadence, bike)
            if (moves > 4) "bike $run: $watts W at $cadence rpm, $moves moves" else null
        }
        assertTrue("hunting (over 4 moves in 2 min): $hunting", hunting.isEmpty())
    }

    @Test fun theTopLevelsKeepAUsableSlope() {
        // The seed curve turns down at level 96: its slope there floored the watts per level at 1.
        val model = PowerModel()
        assertTrue((93..99).all { model.wattsPerLevel(it, 90f) >= 3f })
        assertEquals(PowerModel.seedWatts(11) - PowerModel.seedWatts(10), model.wattsPerLevel(10, 90f), .01f)
    }
}
