package com.spop.poverlay.control

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only the mainboard platform identifies a Bike+; Topaz tablets are shared with Row/Tread. */
fun supportsBikeControl(isPeloton: Boolean, platform: String?, model: String = ""): Boolean {
    if (!isPeloton) return false
    val machine = platform?.trim()?.lowercase()
    if (machine == "caesar" || machine == "aurora" || machine == "v1" ||
        com.spop.poverlay.util.isTreadPlatform(machine)) return false
    return machine == "titan" || com.spop.poverlay.util.isG700CrossTrainerModel(model)
}

data class BikeSample(val power: Float, val cadence: Float, val resistance: Int, val timestamp: Long)
enum class ControlMode { Manual, Erg, Simulation, Resistance }
data class ControlState(
    val connected: Boolean = false,
    val mode: ControlMode = ControlMode.Manual,
    val targetWatts: Int = 150,
    val targetResistance: Int = 0,
    val targetIncline: Float = 0f,
    val wattsPerShift: Int = 10,
    val inclineSensitivity: Float = 2f,
    val externalControl: String? = null,
    val shiftOffset: Int = 0,
    val shiftSize: Int = 2,
    val gain: Float = .007f,
    /** Modeled-jump ramp speed in resistance levels per second (rider preference). */
    val rampRate: Int = BikeControl.RAMP_RATE_DEFAULT,
    val permissionLostCount: Int = 0,
    val message: String = "Waiting for Bike+"
)
internal sealed interface TrainerTarget {
    data class Power(val watts: Int) : TrainerTarget
    data class Resistance(val level: Int) : TrainerTarget
}

data class Simulation(val wind: Float, val grade: Float, val rolling: Float, val drag: Float,
    val massKg: Float = 85f) : TrainerTarget {
    companion object {
        private const val REFERENCE_MASS_KG = 85f
        internal const val DEFAULT_GRAVITY = 9.80665f
        internal const val DEFAULT_EFFICIENCY = .97f
        internal const val RESISTANCE_POINTS_PER_GRADE_PERCENT = 2f
        private const val REFERENCE_SPEED_MPS = 30f / 3.6f
        internal val FlatRoad = Simulation(wind = 0f, grade = 0f, rolling = .004f, drag = .51f)

        internal fun fromFtms(bytes: ByteArray): Simulation {
            fun signed(index: Int) =
                ((bytes[index].toInt() and 255) or (bytes[index + 1].toInt() shl 8)).toShort().toInt()

            return Simulation(
                wind = signed(1) * .001f,
                grade = signed(3) * .01f,
                rolling = (bytes[5].toInt() and 255) * .0001f,
                drag = (bytes[6].toInt() and 255) * .01f,
            )
        }
    }
    // A repeatable resistance model: 2 Peloton points per percent grade, with wind and
    // rolling resistance expressed as equivalent grade at 30 km/h and 85 kg total mass.
    // This is a trainer feel model, not a claim of calibrated road power or rider mass.
    fun resistanceOffset(sensitivity: Float = RESISTANCE_POINTS_PER_GRADE_PERCENT): Float {
        val extraForce = dragForce(REFERENCE_SPEED_MPS) - FlatRoad.dragForce(REFERENCE_SPEED_MPS)
        val terrain = (grade + (rolling - FlatRoad.rolling) * 100f) * (massKg / REFERENCE_MASS_KG)
        return sensitivity * (terrain + extraForce / (REFERENCE_MASS_KG * DEFAULT_GRAVITY) * 100f)
    }

    internal fun virtualSpeed(
        speedMps: Float,
        watts: Float,
        massKg: Float,
        seconds: Float,
        drivetrainEfficiency: Float = DEFAULT_EFFICIENCY,
        gravity: Float = DEFAULT_GRAVITY,
        gradeOffset: Float = 0f,
    ): Float {
        val slope = (grade + gradeOffset) / 100f
        val roadForce = massKg * gravity * (slope + rolling) / kotlin.math.sqrt(1f + slope * slope)
        val wheelWatts = watts * drivetrainEfficiency
        val halfMass = massKg * .5f
        var energy = halfMass * speedMps * speedMps

        // Advance energy instead of dividing power by speed, so starts work at zero speed.
        fun netPower(energyJoules: Float): Float {
            val speed = kotlin.math.sqrt(energyJoules / halfMass)
            return wheelWatts - speed * (roadForce + dragForce(speed))
        }

        val steps = kotlin.math.ceil(seconds / .1f).toInt().coerceAtLeast(1)
        val stepSeconds = seconds / steps
        repeat(steps) {
            val startPower = netPower(energy)
            val midpoint = (energy + startPower * stepSeconds * .5f).coerceAtLeast(0f)
            val stepPower = if (midpoint == 0f && startPower < 0f) startPower else netPower(midpoint)
            energy = (energy + stepPower * stepSeconds).coerceAtLeast(0f)
        }
        return kotlin.math.sqrt(energy / halfMass)
    }

    private fun dragForce(speedMps: Float): Float {
        val airSpeed = speedMps + wind
        return drag * airSpeed * abs(airSpeed)
    }
}

/** Serialized, clock-injected control core. No Android stubs or sleeping threads in tests.
 * Motor transaction and proportional ERG approach inspired by dwj300's PR #50.
 */
class BikeControl(
    val supported: Boolean,
    private val clock: () -> Long,
    private val writeResistance: (Int) -> Boolean
) {
    private val mutableState = MutableStateFlow(ControlState())
    val state = mutableState.asStateFlow()
    private var sample: BikeSample? = null
    private var owner: String? = null
    private var filteredPower: Float? = null
    private var requestedResistance = 0f
    private var expectedResistance: Int? = null
    private var commandTime = 0L
    /** When the trim last wrote a level (see TRIM_DWELL_MS). */
    private var lastTrimWriteAt = 0L
    /** Whether the trim's current miss is under TRIM_DWELL_MAX_LEVELS levels (set each trim tick). */
    private var trimSmallMiss = false
    /** The filtered reading has caught up with the level shown (TRIM_SETTLED_MS, TRIM_SETTLED_LEVEL_FRACTION): its miss can be remembered. */
    private var trimSettled = false
    private var shownLevel = -1
    private var shownLevelSince = 0L
    /** Restart the power filter, and with it the settle clock: a miss counts as settled only TRIM_SETTLED_MS after. */
    private fun resetPowerFilter() { filteredPower = null; shownLevel = -1; recentPower.clear() }
    /** The last second of power readings (time, watts): their mean says whether the filter has caught up, noise aside. */
    private val recentPower = ArrayDeque<Pair<Long, Float>>()
    // The level the trim last stepped away from, and how far off the target it was there (see TRIM_REVERSAL_MS).
    private var trimLeftLevel = -1
    private var trimLeftMiss = 0f
    private var trimLeftTarget = 0
    private var trimLeftAt = 0L
    private var ackTimeoutMs = ACK_TIMEOUT_MS
    private var previousTick = 0L
    private var simBase = 0f
    private var simulation = Simulation.FlatRoad
    private var pausedMode: ControlMode? = null
    private var pausedShift = 0
    private var pausedResistance = 0
    private var externalPower: com.spop.poverlay.sensor.power.ExternalPowerReading? = null
    // Feed-forward: jump toward the level the power model predicts for a new ERG target,
    // then hold off integral feedback until the motor and the reported power settle.
    val powerModel = PowerModel()
    private var feedForwardTarget: Int? = null
    /** The cadence a modeled jump was sized from, whether it was a drop, and the level it started from (re-planning). */
    private var feedForwardCadence = 0f
    /** The rider's cadence when the target changed (a drop re-plans only once they've moved from it). */
    private var feedForwardStartCadence = 0f
    private var feedForwardDrop = false
    private var feedForwardFrom = 0
    /** The last REPLAN_WINDOW_MS of cadence readings (time, rpm): steady and moved means re-plan the jump. */
    private val recentCadence = ArrayDeque<Pair<Long, Float>>()
    private var feedForwardUntil = 0L
    private var feedForwardLevel = 0f
    // The settle window starts when the bike reports the modeled level, not when it was
    // commanded: on long jumps the motor runs slower than the command rate.
    private var feedForwardArrivalPending = false
    private var feedForwardDeadline = 0L
    // Smooth ramp toward the modeled level: one level per 100 ms tick, so the motor turns
    // continuously instead of moving in bursts between write/echo round trips.
    private var rampLevel: Float? = null
    private var rampUp = true
    private var rampExtreme: Int? = null
    // Readings one level against the ramp, counted per new sample: a single boundary blip is not a knob move.
    private var againstSamples = 0
    private var againstSampleTime = Long.MIN_VALUE
    private var rampTime = 0L
    private var rampOffSince = 0L
    private var steadyResistance = -1
    private var steadySince = 0L
    // Cadence smoothed over a few seconds: the rider's cadence wobbles right at an interval
    // change, and one rpm moves the modeled level by up to a whole step near 350 W.
    private var cadenceAverage: Float? = null
    private var cadenceAverageTime = 0L
    // Since when the rider has been continuously below the model's range (but still pedaling):
    // after LOW_CADENCE_FORGET_MS the old average no longer describes them.
    private var belowModelSince: Long? = null
    // Set when that average was forgotten: the next rise into the model's range is a fresh spin-up.
    private var cadenceForgotten = false
    private val cadenceHistory = CadenceHistory()
    // When the rider (re)started pedaling. While they spin up the cadence average is still low:
    // on Oct 31 a jump sized for a 55 rpm average put out ~285 W at 75 rpm. So a request for more
    // power waits at the current level until SPIN_UP_MS of pedaling, then jumps for the real cadence.
    // Pedaling starts at PEDALING_START_RPM and only stops below PEDALING_STOP_RPM, so a dip or
    // low-cadence riding does not restart the window.
    private var pedaling = false
    private var pedalingSince = 0L
    // The wait ends early once the rider's cadence has been steady (SPIN_UP_STEADY_RPM over
    // SPIN_UP_STEADY_MS, after at least SPIN_UP_MIN_MS of pedaling): on Nov 2 the rider was at a
    // steady 92 rpm 3 s after starting but the fixed 15 s wait held 165 W back another 9 s.
    private var spinUpDone = false
    private val spinUpSamples = ArrayDeque<Pair<Long, Float>>()
    private var waitingTarget: Int? = null
    private var waitSince = 0L
    private var targetChangedAt = 0L

    /**
     * Debug trace of what ERG control sees and decides: controller commands, target changes
     * (with the cadence and modeled level used), ramp/settle progress, every resistance write
     * with its reason, stops, and a 1 s snapshot while a mode is active. Null (the default)
     * costs nothing: Kotlin skips building the message on a null safe call.
     */
    @Volatile var trace: ((String) -> Unit)? = null
    private var lastSnapshot = 0L
    // Last feedback (trim) values, for the trace; cleared while a modeled jump owns the level.
    private var lastFiltered: Float? = null
    private var lastError: Float? = null
    private var lastBand: Float? = null

    @Synchronized fun useExternalPower(reading: com.spop.poverlay.sensor.power.ExternalPowerReading?) {
        val next = reading?.takeIf { com.spop.poverlay.sensor.power.freshExternalPower(it, clock()) != null }
        if (externalPower?.address != next?.address) {
            if (state.value.mode == ControlMode.Erg || pausedMode == ControlMode.Erg)
                stop("Power source changed · restart ERG")
            resetPowerFilter()
        }
        externalPower = next
    }

    @Synchronized fun tune(shiftSize: Int, gain: Float,
        wattsPerShift: Int = state.value.wattsPerShift,
        inclineSensitivity: Float = state.value.inclineSensitivity,
        rampRate: Int = state.value.rampRate) {
        mutableState.value = state.value.copy(shiftSize = shiftSize.coerceIn(1, 10),
            rampRate = rampRate.coerceIn(RAMP_RATE_MIN, RAMP_RATE_MAX),
            wattsPerShift = wattsPerShift.coerceIn(1, 50),
            inclineSensitivity = if (inclineSensitivity.isFinite()) inclineSensitivity.coerceIn(0f, 5f) else 2f,
            gain = if (gain.isFinite()) gain.coerceIn(.001f, .03f) else .007f)
    }

    /**
     * Step the ramp speed to the next preset (see [nextRampRate]) without touching the other tuning.
     * Takes effect on the next ramp tick, so it can be changed mid-ride from the overlay.
     */
    @Synchronized fun cycleRampRate(): Int {
        val next = nextRampRate(state.value.rampRate)
        tune(state.value.shiftSize, state.value.gain, rampRate = next)
        trace?.invoke("tune rampRate=$next/s source=overlay")
        return next
    }

    @Synchronized fun acceptSample(value: BikeSample?) {
        if (!supported) return
        if (value == null || !value.power.isFinite() || value.power < 0 ||
            !value.cadence.isFinite() || value.cadence < 0 || value.resistance !in 0..100) {
            sample = null
            unavailable("Bike+ disconnected")
            return
        }
        sample = value
        if (clock() - value.timestamp !in 0..1500) { unavailable("Bike+ data is stale"); return }
        mutableState.value = state.value.copy(connected = true,
            targetResistance = if (state.value.mode == ControlMode.Manual) value.resistance else state.value.targetResistance,
            message = if (!state.value.connected) "Ready" else state.value.message)
    }

    private fun fresh(): Boolean = supported && sample?.let { clock() - it.timestamp in 0..1500 } == true
    private fun unavailable(reason: String) {
        stop(reason)
        // After a gap the rider may have stopped: spin-up protection applies again on reconnect.
        pedaling = false
        cadenceAverage = null
        mutableState.value = state.value.copy(connected = false)
    }
    @Synchronized fun stop(reason: String = "Manual control", releaseControl: Boolean = true) {
        if (state.value.mode != ControlMode.Manual || pausedMode != null)
            trace?.invoke("stop reason=\"$reason\" mode=${state.value.mode} level=${sample?.resistance}")
        val lostPermission = releaseControl && owner != null
        if (releaseControl) owner = null
        pausedMode = null
        expectedResistance = null
        resetPowerFilter()
        clearFeedForward()
        resetTrimMemory()
        mutableState.value = state.value.copy(mode = ControlMode.Manual, shiftOffset = 0, message = reason, externalControl = null,
            targetResistance = sample?.resistance ?: state.value.targetResistance,
            permissionLostCount = state.value.permissionLostCount + if (lostPermission) 1 else 0)
    }
    /** A new ERG session starts with no trim history: no dwell from an old write, no level to avoid stepping back to. */
    private fun resetTrimMemory() {
        lastTrimWriteAt = 0L
        trimSmallMiss = false; trimSettled = false; shownLevel = -1; shownLevelSince = 0L; recentPower.clear()
        trimLeftLevel = -1; trimLeftMiss = 0f; trimLeftTarget = 0; trimLeftAt = 0L
    }
    @Synchronized fun disconnect(client: String) { if (owner == client) stop("Controller disconnected") }
    @Synchronized fun disconnectTransport(prefix: String) { if (owner?.startsWith(prefix) == true) stop("Controller disconnected") }

    private fun setMode(mode: ControlMode) {
        pausedMode = null
        if (state.value.mode != mode) {
            trace?.invoke("mode ${state.value.mode}->$mode level=${sample!!.resistance}")
            requestedResistance = sample!!.resistance.toFloat()
            expectedResistance = sample!!.resistance
            commandTime = clock()
            previousTick = clock()
            resetPowerFilter()
            simBase = requestedResistance
            feedForwardTarget = null
            feedForwardUntil = 0L
            feedForwardArrivalPending = false
            rampLevel = null
            resetTrimMemory()
            mutableState.value = state.value.copy(mode = mode, shiftOffset = 0)
        }
        mutableState.value = state.value.copy(message = "${mode.name} active")
    }
    private fun applyTarget(target: TrainerTarget, source: String?): Boolean {
        if (!fresh()) return false
        when (target) {
            is TrainerTarget.Power -> {
                if (target.watts !in 25..1000) return false
                setMode(ControlMode.Erg)
                mutableState.value = state.value.copy(targetWatts = target.watts, externalControl = source)
            }
            is TrainerTarget.Resistance -> {
                if (target.level !in 0..100) return false
                setMode(ControlMode.Resistance)
                mutableState.value = state.value.copy(targetResistance = target.level, message = "Manual active", externalControl = source)
            }
            is Simulation -> {
                if (!target.grade.isFinite() || target.grade !in -327.68f..327.67f) return false
                simulation = target
                setMode(ControlMode.Simulation)
                mutableState.value = state.value.copy(targetIncline = target.grade, externalControl = source)
            }
        }
        return true
    }

    // A broadcast ANT channel has no per-head-unit connect/disconnect or Request Control.
    // An explicit FTMS lease takes precedence for its entire lifetime.
    @Synchronized internal fun applyFitnessEquipmentTarget(target: TrainerTarget): Boolean =
        owner == null && applyTarget(target, FITNESS_EQUIPMENT_SOURCE)

    @Synchronized internal fun disconnectFitnessEquipment() {
        if (state.value.externalControl == FITNESS_EQUIPMENT_SOURCE) stop("ANT+ trainer disconnected")
    }

    @Synchronized internal fun measuredResistance(): Int? = if (fresh()) sample?.resistance else null

    @Synchronized fun localErg(watts: Int): Boolean = applyTarget(TrainerTarget.Power(watts), null)
    @Synchronized fun localSimulation(grade: Float = state.value.targetIncline): Boolean {
        return applyTarget(Simulation.FlatRoad.copy(grade = grade), null)
    }
    // Local adjustments do not acquire or revoke the remote FTMS lease. The next
    // command from its owner wins, including while the settings dialog is open.
    @Synchronized fun localManual(): Boolean {
        if (!fresh()) return false
        return localResistance(sample!!.resistance)
    }
    @Synchronized fun localResistance(level: Int): Boolean {
        return applyTarget(TrainerTarget.Resistance(level), null)
    }
    @Synchronized fun shift(direction: Int) {
        if (!fresh()) return
        val step = direction.coerceIn(-1, 1)
        if (step == 0) return
        when (state.value.mode) {
            ControlMode.Erg -> { localErg((state.value.targetWatts + step * state.value.wattsPerShift).coerceIn(25, 1000)); return }
            ControlMode.Manual, ControlMode.Resistance -> {
                val base = if (state.value.mode == ControlMode.Manual) sample!!.resistance else state.value.targetResistance
                localResistance((base + step * state.value.shiftSize).coerceIn(0, 100)); return
            }
            ControlMode.Simulation -> Unit
        }
        val base = simBase + simulation.resistanceOffset(state.value.inclineSensitivity)
        val current = (base + state.value.shiftOffset).coerceIn(0f, 100f)
        val next = (current + direction.coerceIn(-1, 1) * state.value.shiftSize).coerceIn(0f, 100f)
        mutableState.value = state.value.copy(shiftOffset = (next - base).roundToInt(), externalControl = null)
    }

    /** Called at 100 ms; only new telemetry drives feedback, except an active ramp. Stale data disarms control. */
    private var lastSampleTime = Long.MIN_VALUE
    @Synchronized fun tick() {
        if (externalPower != null && com.spop.poverlay.sensor.power.freshExternalPower(externalPower, clock()) == null)
            useExternalPower(null)
        if (!fresh()) { if (state.value.connected) unavailable("Bike+ data is stale"); return }
        val reading = sample ?: return
        val newSample = reading.timestamp != lastSampleTime
        if (!newSample && rampLevel == null) return
        if (newSample) {
            lastSampleTime = reading.timestamp
            learnPowerModel(reading)
            averageCadence(reading)
            cadenceHistory.record(reading.timestamp, reading.cadence)
        }
        if (state.value.mode == ControlMode.Manual) return
        if (newSample && clock() - lastSnapshot >= SNAPSHOT_MS) {
            lastSnapshot = clock()
            trace?.invoke("snap mode=${state.value.mode} target=${state.value.targetWatts} power=${f1(reading.power)}" +
                " ext=${externalPower?.watts} filt=${lastFiltered?.let(::f1)} cad=${f1(reading.cadence)}" +
                " cadAvg=${cadenceAverage?.let(::f1)} level=${reading.resistance} req=${f1(requestedResistance)}" +
                " err=${lastError?.let(::f1)} band=${lastBand?.let(::f1)} ff=${feedForwardActive()} ramp=${rampLevel?.let(::f1)}")
        }
        replanJump(reading)
        if (rampLevel != null) { rampTick(reading); return }
        val dt = ((clock() - previousTick) / 1000f).coerceIn(0f, .4f)
        previousTick = clock()
        val expected = expectedResistance
        if (expected != null && reading.resistance != expected) {
            // Allow the binder target echo to catch up. Do not keep moving the motor
            // against a knob override or a mainboard that ignored a write.
            if (clock() - commandTime > ackTimeoutMs) stop("Resistance changed manually or command not acknowledged")
            return
        }
        if (reading.cadence < PEDALING_STOP_RPM) {
            resetPowerFilter()
            requestedResistance = reading.resistance.toFloat()
            // A stop mid-ramp drops the expectation (the stopped bike may never finish the last
            // write). Once the reading has been still for the acknowledgement window, expect it
            // again, so a knob turned while stopped is still caught as a manual override.
            if (expectedResistance == null && clock() - steadySince >= ACK_TIMEOUT_MS) {
                expectedResistance = reading.resistance
                commandTime = clock()
                ackTimeoutMs = ACK_TIMEOUT_MS
            }
            // A stop ends any jump or settle hold: on restart the target is judged afresh,
            // with spin-up protection, rather than resuming the old jump.
            if (feedForwardTarget != null || feedForwardActive() || waitingTarget != null) clearFeedForward()
            return
        }
        val target = when (state.value.mode) {
            ControlMode.Erg -> {
                val external = com.spop.poverlay.sensor.power.freshExternalPower(externalPower, clock())
                val measured = external ?: reading.power
                val targetWatts = state.value.targetWatts
                // The wait is bounded: a rider who never reaches PEDALING_START_RPM still gets
                // feedback after SPIN_UP_MS instead of holding forever.
                if (feedForwardTarget != targetWatts && external == null && spinningUp() &&
                    targetWatts - measured >= FEED_FORWARD_MIN_WATTS &&
                    (waitingTarget != targetWatts || clock() - waitSince < SPIN_UP_MS)) {
                    if (waitingTarget != targetWatts) {
                        waitingTarget = targetWatts
                        waitSince = clock()
                        trace?.invoke("wait spin-up target=$targetWatts measured=${f1(measured)} level=${reading.resistance}" +
                            " cad=${f1(reading.cadence)} cadAvg=${cadenceAverage?.let(::f1)}" +
                            " pedaling=${if (!pedaling) "no" else "${clock() - pedalingSince}ms"}")
                    }
                    resetPowerFilter()
                    requestedResistance = reading.resistance.toFloat()
                    return
                }
                waitingTarget = null
                val landing = feedForwardTarget
                if (landing != null && landing != targetWatts && feedForwardActive() &&
                    abs(targetWatts - landing) < FEED_FORWARD_MIN_WATTS) {
                    // A small nudge while a jump is still landing (a cooldown ramp re-targets by 1 W every few
                    // seconds) keeps the jump and its settle: judging it afresh trims against the power still
                    // falling from the effort (148 W one second into a 355 -> 149 W drop trimmed down to 109 W).
                    trace?.invoke("target from=$landing to=$targetWatts measured=${f1(measured)} level=${reading.resistance}" +
                        " action=keep jump")
                    feedForwardTarget = targetWatts
                } else if (feedForwardTarget != targetWatts) {
                    val previousTarget = feedForwardTarget
                    feedForwardTarget = targetWatts
                    targetChangedAt = clock()
                    // Drops use the cadence held at about the new target (or the rider's typical
                    // cadence): riders settle back from a hard effort's higher cadence within seconds.
                    // The remembered cadence is floored at the current average minus DROP_CADENCE_ALLOWANCE:
                    // that covers the post-effort settle (102 -> 88 rpm) but a remembered slow cadence
                    // (a 60 rpm warm-up) cannot size a heavy "drop" for a rider now at 95 rpm.
                    // Only a real easing-off is a drop: a lower target that is still above the measured power
                    // (320 -> 300 W while the 150 -> 320 W ramp is in flight) is still a rise.
                    val drop = previousTarget != null && targetWatts < previousTarget && measured > targetWatts
                    val held = if (drop) cadenceHistory.cadenceAt(targetWatts, clock()) else null
                    val typical = if (drop && held == null) cadenceHistory.typicalCadence(clock()) else null
                    val remembered = held ?: typical
                    val current = cadenceAverage ?: reading.cadence
                    val floor = current - DROP_CADENCE_ALLOWANCE
                    // A rise to a target the rider has already held uses the faster cadence they held there (Nov 21:
                    // 362 W efforts ridden at 100 rpm, jumps sized from the 92 rpm float landed one level heavy, 56 for
                    // 55, every time), at most RISE_CADENCE_ALLOWANCE above now so a stale memory can't land far light.
                    val heldRise = if (!drop) cadenceHistory.cadenceAt(targetWatts, clock())?.takeIf { it > current } else null
                    val cadence = when {
                        drop && remembered != null -> maxOf(remembered, floor)
                        heldRise != null -> minOf(heldRise, current + RISE_CADENCE_ALLOWANCE)
                        else -> current
                    }
                    val cadenceSource = when {
                        heldRise != null -> "heldRise"
                        drop && remembered != null && floor > remembered -> "floor"
                        held != null -> "held"
                        typical != null -> "median2m"
                        cadenceAverage != null -> "avg5s"
                        else -> "reading"
                    }
                    // After spin-up, a rider still below the model's range (50 rpm) gets plain feedback.
                    val lowCadence = cadenceAverage.let { it == null || it < MODEL_MIN_CADENCE }
                    // Only large requests jump; small ones keep the existing smooth trim.
                    // The model predicts Bike+ native power, so an external meter keeps pure feedback.
                    // Beyond the fitted range the model is unreliable: jump no higher than
                    // FEED_FORWARD_MAX_LEVEL and let ordinary feedback climb the rest.
                    // A drop, or any request while spinning up (only easing off gets here then), never adds resistance.
                    val modeled = if (external == null && !lowCadence && abs(targetWatts - measured) >= FEED_FORWARD_MIN_WATTS)
                        powerModel.nearestLevelFor(targetWatts.toFloat(), cadence)?.coerceAtMost(FEED_FORWARD_MAX_LEVEL)
                            ?.let { if (drop || spinningUp()) minOf(it, reading.resistance) else it } else null
                    // A "jump" to the current level is no jump: no settle hold, ordinary feedback takes it.
                    val level = modeled?.takeIf { it != reading.resistance }
                    trace?.invoke("target from=$previousTarget to=$targetWatts measured=${f1(measured)}" +
                        " ext=${external != null} level=${reading.resistance} cad=${f1(reading.cadence)}" +
                        " cadAvg=${cadenceAverage?.let(::f1)} cadUsed=${f1(cadence)} cadSrc=$cadenceSource" +
                        " action=" + when {
                            level != null -> "jump to=$level rate=${state.value.rampRate}/s"
                            modeled != null -> "trim(at level)"
                            external != null -> "trim(external power)"
                            lowCadence -> "trim(low cadence)"
                            abs(targetWatts - measured) < FEED_FORWARD_MIN_WATTS -> "trim(small change)"
                            else -> "trim(no model)"
                        })
                    if (level != null) {
                        feedForwardCadence = cadence; feedForwardStartCadence = current; feedForwardDrop = drop || spinningUp(); feedForwardFrom = reading.resistance
                        feedForwardLevel = level.toFloat()
                        feedForwardUntil = clock() + FEED_FORWARD_SETTLE_MS
                        feedForwardArrivalPending = true
                        feedForwardDeadline = clock() + FEED_FORWARD_MAX_MS
                        resetPowerFilter()
                        lastFiltered = null; lastError = null; lastBand = null
                        rampLevel = reading.resistance.toFloat()
                        rampUp = level >= reading.resistance
                        rampExtreme = null
                        againstSamples = 0
                        rampTime = clock() - RAMP_TICK_MS
                        rampOffSince = 0L
                        rampTick(reading)
                        return
                    } else {
                        feedForwardUntil = 0L
                        feedForwardArrivalPending = false
                        feedForwardDeadline = 0L
                    }
                }
                if (feedForwardArrivalPending && reading.resistance == feedForwardLevel.roundToInt()) {
                    trace?.invoke("arrive level=${reading.resistance} after=${clock() - targetChangedAt}ms power=${f1(measured)}" +
                        " cad=${f1(reading.cadence)} settle=${FEED_FORWARD_SETTLE_MS}ms")
                    feedForwardArrivalPending = false
                    feedForwardUntil = maxOf(feedForwardUntil, clock() + FEED_FORWARD_SETTLE_MS)
                }
                if (!feedForwardActive() && clock() - targetChangedAt >= STEADY_AFTER_CHANGE_MS && abs(measured - targetWatts) <= 7f)
                    cadenceHistory.recordSteady(reading.timestamp, reading.cadence, targetWatts)
                if (feedForwardActive()) feedForwardLevel
                else {
                    val power = filteredPower?.let { it + dt / (2f + dt) * (measured - it) } ?: measured
                    filteredPower = power
                    val error = targetWatts - power
                    // Hold within half a resistance level (at least 3 W): one level is about
                    // 6 W near 160 W but 13 W near 345 W, so a fixed 3 W band hunted at high power.
                    val level = requestedResistance.roundToInt().coerceIn(0, 99)
                    val cadence = cadenceAverage ?: reading.cadence
                    val wattsPerLevel = powerModel.wattsPerLevel(level, cadence)
                    val band = maxOf(MIN_DEADBAND_WATTS, DEADBAND_LEVEL_FRACTION * wattsPerLevel)
                    lastFiltered = power
                    lastError = error
                    lastBand = band
                    // Trim in levels per watt of error scaled to the local watts per level, so the loop is as calm at
                    // 362 W (~13 W/level) as at 165 W (~6 W/level). Unscaled it hunted 52<->57 on Nov 21 efforts
                    // (322-413 W at a steady 100 rpm) while the same gain was smooth at endurance power.
                    // Scaled down at high power only, never up: a small local slope must not multiply the gain.
                    // After a level change the reading needs a moment (2 s filter, ~0.4 s report lag) before it
                    // shows that level: a trim stepping again on the old reading went 42->43->44 within a second and
                    // never tried 43 (Nov 29, 165 W after the Pause). Big misses still act at once.
                    trimSmallMiss = abs(error) < TRIM_DWELL_MAX_LEVELS * wattsPerLevel
                    // Settled: the reading has shown this level past the report lag and the filter has caught up with
                    // it. A miss read on the way in is the levels below still draining out of the filter: remembered,
                    // it once held 47 (200.5 W) for a minute against 46 (189.6 W) at 190 W with an external meter (review of #118).
                    if (reading.resistance != shownLevel) { shownLevel = reading.resistance; shownLevelSince = clock() }
                    recentPower.addLast(clock() to measured)
                    while (recentPower.first().first < clock() - TRIM_SETTLED_WINDOW_MS) recentPower.removeFirst()
                    trimSettled = clock() - shownLevelSince >= TRIM_SETTLED_MS &&
                        abs(power - recentPower.map { it.second }.average().toFloat()) <= TRIM_SETTLED_LEVEL_FRACTION * wattsPerLevel
                    val dwell = clock() - lastTrimWriteAt < TRIM_DWELL_MS && trimSmallMiss
                    requestedResistance + if (abs(error) <= band || dwell) 0f
                        else state.value.gain * error * dt / .1f * (TRIM_REF_WATTS_PER_LEVEL / wattsPerLevel).coerceAtMost(1f)
                }
            }
            ControlMode.Simulation -> simBase + simulation.resistanceOffset(state.value.inclineSensitivity) + state.value.shiftOffset
            ControlMode.Resistance -> state.value.targetResistance.toFloat()
            else -> return
        }
        // Limit every mode outside a modeled ramp to 3 Peloton resistance points / second,
        // including mode changes. Modeled jumps travel only through rampTick() at the rider's
        // ramp speed; during the settle hold that follows, the level is already at its goal.
        val jump = state.value.mode == ControlMode.Erg && feedForwardActive()
        requestedResistance = target.coerceIn(requestedResistance - RESISTANCE_RATE * dt, requestedResistance + RESISTANCE_RATE * dt).coerceIn(0f, 100f)
        val next = requestedResistance.roundToInt()
        if (next != reading.resistance) {
            trace?.invoke("write level=$next from=${reading.resistance} why=" + when {
                jump -> "settle"
                state.value.mode == ControlMode.Erg -> "trim err=${lastError?.let(::f1)} band=${lastBand?.let(::f1)} filt=${lastFiltered?.let(::f1)}"
                else -> state.value.mode.name.lowercase()
            })
            val trimStep = !jump && state.value.mode == ControlMode.Erg
            val miss = abs(lastError ?: 0f)
            // Stepping back to the level just left, for the same target: stay on whichever of the two missed by less.
            // The hold band is half the seed curve's slope, so where this bike's real step is bigger (150 W at 42,
            // 164 W at 43, target 157) both levels sit outside it and the trim flipped 42<->43 every ~6 s
            //. A miss that has grown past the one left behind (cadence moved) still steps.
            if (trimStep && next == trimLeftLevel && state.value.targetWatts == trimLeftTarget &&
                clock() - trimLeftAt < TRIM_REVERSAL_MS && miss <= trimLeftMiss) {
                requestedResistance = reading.resistance.toFloat()
                return
            }
            if (!writeResistance(next)) { stop("Resistance command failed"); return }
            if (trimStep) {
                // Only a small, settled miss is remembered: a big one is read on the way past (kept, it held an
                // overshoot at 60 for a minute against 59), an unsettled one is the last level still in the filter.
                trimLeftLevel = if (trimSmallMiss && trimSettled) reading.resistance else -1
                trimLeftMiss = miss; trimLeftTarget = state.value.targetWatts; trimLeftAt = clock()
                lastTrimWriteAt = clock()
                // A small trim step starts the next level fresh, half a level from stepping either way. Only small
                // ones: snapping on every write made each further level cost half the integral, so a big miss moved
                // 5 levels/s past the 3/s limit and an external-meter drop 362 -> 165 W ran on to level 34 (89 W)
                // instead of 39.
                if (trimSmallMiss) requestedResistance = next.toFloat()
            }
            ackTimeoutMs = ACK_TIMEOUT_MS + if (jump) abs(next - reading.resistance) * ACK_MS_PER_LEVEL else 0L
            expectedResistance = next
            commandTime = clock()
        }
    }

    /**
     * Advance the ramp toward the modeled level at RAMP_RATE. The binder echo may trail the
     * ramp by a few levels; staying further off it for the acknowledgement window means a
     * knob override or ignored writes, so control stops as it does for single writes.
     */
    private fun rampTick(reading: BikeSample) {
        val ramp = rampLevel ?: return
        val goal = feedForwardLevel.roundToInt()
        if (state.value.mode != ControlMode.Erg || state.value.targetWatts != feedForwardTarget || reading.cadence < PEDALING_STOP_RPM) {
            trace?.invoke("ramp cancelled at=${reading.resistance} goal=$goal mode=${state.value.mode}" +
                " target=${state.value.targetWatts} cad=${f1(reading.cadence)}")
            // Nothing of the cancelled jump may survive: no settle hold aimed at its goal.
            // A changed target keeps feedForwardTarget so the next tick still sees the drop/rise.
            val targetChanged = state.value.mode == ControlMode.Erg && state.value.targetWatts != feedForwardTarget
            val keep = feedForwardTarget
            clearFeedForward()
            if (targetChanged) feedForwardTarget = keep
            // The last ramp write is usually ahead of the echo: keep expecting it (with time to arrive)
            // rather than the lagging reading, or the arriving echo would look like a knob override.
            // A real knob move never reaches the written level, so it still times out and stops.
            if (reading.cadence < PEDALING_STOP_RPM) {
                // Stopped mid-ramp: the bike may not finish the last write while nobody pedals, so
                // expect nothing; the next write after the rider restarts sets a fresh expectation.
                requestedResistance = reading.resistance.toFloat()
                expectedResistance = null
                commandTime = clock()
                previousTick = clock()
                return
            }
            val written = expectedResistance ?: reading.resistance
            requestedResistance = written.toFloat()
            expectedResistance = written
            ackTimeoutMs = ACK_TIMEOUT_MS + abs(written - reading.resistance) * ACK_MS_PER_LEVEL
            commandTime = clock()
            previousTick = clock()
            return
        }
        // The echo trails the ramp but never runs against it: a reading that falls back from the
        // furthest level reached (or rises, on a downward ramp) is the knob, so stop, whatever the size.
        rampExtreme = rampExtreme?.let { if (rampUp) maxOf(it, reading.resistance) else minOf(it, reading.resistance) }
            ?: reading.resistance
        val against = if (rampUp) rampExtreme!! - reading.resistance else reading.resistance - rampExtreme!!
        if (against <= 0) againstSamples = 0
        else if (reading.timestamp != againstSampleTime) { againstSamples++; againstSampleTime = reading.timestamp }
        // Two levels back at once, or one level back on two samples in a row (~400 ms): a single
        // one-level blip at a level boundary is not treated as a knob move.
        if (against >= KNOB_AGAINST_RAMP_LEVELS || (against >= 1 && againstSamples >= KNOB_AGAINST_RAMP_SAMPLES)) {
            trace?.invoke("ramp knob override level=${reading.resistance} extreme=$rampExtreme goal=$goal")
            stop("Resistance changed manually")
            return
        }
        if (against >= 1) {
            // Hold the ramp until the next reading: with no write in between, a knob turn stays
            // visible and is confirmed, while a boundary blip clears by itself.
            rampTime = clock()
            return
        }
        val expected = expectedResistance
        if (expected != null && abs(reading.resistance - expected) > RAMP_ECHO_LAG_LEVELS) {
            // Pause rather than keep writing against a knob that has been moved.
            if (rampOffSince == 0L) rampOffSince = clock()
            else if (clock() - rampOffSince > ACK_TIMEOUT_MS) stop("Resistance changed manually or command not acknowledged")
            rampTime = clock()
            return
        }
        rampOffSince = 0L
        val seconds = ((clock() - rampTime) / 1000f).coerceIn(0f, .2f)
        rampTime = clock()
        val step = state.value.rampRate * seconds
        val next = if (goal > ramp) minOf(ramp + step, goal.toFloat()) else maxOf(ramp - step, goal.toFloat())
        rampLevel = next
        val level = next.roundToInt()
        if (level != expectedResistance && level != reading.resistance) {
            trace?.invoke("write level=$level from=${reading.resistance} why=ramp goal=$goal")
            if (!writeResistance(level)) { stop("Resistance command failed"); return }
            expectedResistance = level
            commandTime = clock()
            ackTimeoutMs = ACK_TIMEOUT_MS + RAMP_ECHO_LAG_LEVELS * ACK_MS_PER_LEVEL
        }
        requestedResistance = level.toFloat()
        if (level == goal) {
            trace?.invoke("ramp done level=$level after=${clock() - targetChangedAt}ms")
            rampLevel = null
            rampExtreme = null
            previousTick = clock()
            // A slow ramp (3 levels/s) may use up the arrival deadline; give the bike its usual time.
            feedForwardDeadline = maxOf(feedForwardDeadline, clock() + ARRIVAL_AFTER_RAMP_MS)
        }
    }

    private fun spinningUp(): Boolean = !pedaling || (!spinUpDone && clock() - pedalingSince < SPIN_UP_MS)

    /**
     * End the spin-up wait once cadence is steady. The 5 s average still trails a rider who has just
     * settled, so it is re-seeded with the steady window's mean: the jump is sized for the cadence the
     * rider is actually holding, not one still climbing from 0.
     */
    private fun checkSpinUpSteady(reading: BikeSample) {
        if (!pedaling || spinUpDone) { if (!pedaling) spinUpSamples.clear(); return }
        val now = clock()
        spinUpSamples.addLast(now to reading.cadence)
        while (spinUpSamples.isNotEmpty() && now - spinUpSamples.first().first > SPIN_UP_STEADY_MS) spinUpSamples.removeFirst()
        if (now - pedalingSince < SPIN_UP_MIN_MS || now - pedalingSince >= SPIN_UP_MS) return
        val oldest = spinUpSamples.firstOrNull() ?: return
        if (spinUpSamples.size < SPIN_UP_STEADY_SAMPLES || now - oldest.first < SPIN_UP_STEADY_MS - SPIN_UP_STEADY_SLACK_MS) return
        val low = spinUpSamples.minOf { it.second }
        val high = spinUpSamples.maxOf { it.second }
        // The allowed range scales with the time the window actually spans, so sparse samples (a window of only
        // 2 s) cannot pass a climb that is too steep over SPIN_UP_STEADY_MS (independent review).
        val span = (now - oldest.first).coerceAtMost(SPIN_UP_STEADY_MS)
        if (low < MODEL_MIN_CADENCE || high - low > SPIN_UP_STEADY_RPM * span / SPIN_UP_STEADY_MS) return
        spinUpDone = true
        val mean = spinUpSamples.map { it.second }.average().toFloat()
        cadenceAverage = mean
        spinUpSamples.clear()
        trace?.invoke("spin-up steady cad=${f1(mean)} range=${f1(high - low)} pedaling=${now - pedalingSince}ms")
    }

    /**
     * The jump's level is sized from one cadence when the target changes, and held through the ramp and the 4.5 s
     * settle. Workouts often prescribe a different cadence for repeats at the same watts, so the cadence used (now,
     * or the one held at that target last time) can be wrong. When the live cadence has been steady for
     * REPLAN_WINDOW_MS at least REPLAN_RPM away from it, the goal level is re-planned for the same watts at the live
     * cadence (review of #119). A drop is already sized for the rider settling back from the effort, so it re-plans
     * once they've changed cadence since the target changed, or kept their cadence for REPLAN_HOLD_MS; it never adds
     * resistance.
     */
    private fun replanJump(reading: BikeSample) {
        recentCadence.addLast(clock() to reading.cadence)
        while (recentCadence.first().first < clock() - REPLAN_WINDOW_MS) recentCadence.removeFirst()
        val target = feedForwardTarget ?: return
        if (state.value.mode != ControlMode.Erg || state.value.targetWatts != target) return
        if (rampLevel == null && !feedForwardActive()) return
        // Bounded: only early in the transition, so cadence that keeps changing can't hold off the trim for good.
        if (clock() - targetChangedAt > REPLAN_MAX_MS) return
        // Only cadence since the target changed: a steady float before it isn't the rider's answer to the new target
        // (it undid the jump sized from the cadence held at that target last time).
        val window = recentCadence.filter { it.first > targetChangedAt }
        val oldest = window.firstOrNull() ?: return
        if (clock() - oldest.first < REPLAN_WINDOW_MS - REPLAN_WINDOW_SLACK_MS) return
        val low = window.minOf { it.second }; val high = window.maxOf { it.second }
        if (low < MODEL_MIN_CADENCE || high - low > REPLAN_STEADY_RPM) return
        // Changed and stayed there: the two halves of the window agree, so the cadence has stopped climbing or falling.
        val half = window.size / 2
        if (abs(window.take(half).map { it.second }.average() - window.drop(half).map { it.second }.average()) > REPLAN_SETTLED_RPM) return
        val live = window.map { it.second }.average().toFloat()
        // A drop is sized for the rider settling back from the effort's cadence: still spinning the effort's
        // cadence is expected, so it re-plans only once they've changed cadence since the target changed.
        if (abs(live - feedForwardCadence) < REPLAN_RPM) return
        // A rider who simply keeps the cadence they had has answered too, once they've held it REPLAN_HOLD_MS: a drop
        // sized from the cadence held at that target last time (88 rpm) lands 30-40 W light for a rider staying at 77.
        if (feedForwardDrop && abs(live - feedForwardStartCadence) < REPLAN_RPM &&
            clock() - targetChangedAt < REPLAN_HOLD_MS) return
        val planned = powerModel.nearestLevelFor(target.toFloat(), live)?.coerceAtMost(FEED_FORWARD_MAX_LEVEL)
            ?.let { if (feedForwardDrop) minOf(it, feedForwardFrom) else it } ?: return
        val goal = feedForwardLevel.roundToInt()
        // Never turn round while the bike is still travelling to the last write: its readings would run against the new
        // ramp and read as a knob turn. Hold at that write and re-plan once the reading has reached it.
        val written = expectedResistance
        if (planned != goal && written != null && reading.resistance != written &&
            (planned - reading.resistance) * (written - reading.resistance) < 0) {
            if (rampLevel != null) { rampLevel = written.toFloat(); feedForwardLevel = written.toFloat() }
            return
        }
        trace?.invoke("replan target=$target cadWas=${f1(feedForwardCadence)} cadNow=${f1(live)} goal=$goal to=$planned")
        feedForwardCadence = live
        if (planned == goal) return
        feedForwardLevel = planned.toFloat()
        feedForwardUntil = clock() + FEED_FORWARD_SETTLE_MS
        feedForwardArrivalPending = true
        feedForwardDeadline = clock() + FEED_FORWARD_MAX_MS
        if (rampLevel == null) {
            // The ramp had finished: ramp again, from the last write (the reading may still trail it), to the new goal.
            val from = expectedResistance ?: reading.resistance
            rampLevel = from.toFloat()
            rampUp = planned >= from
            rampExtreme = null
            againstSamples = 0
            rampTime = clock() - RAMP_TICK_MS
            rampOffSince = 0L
        } else {
            // Mid-ramp: turning round restarts the knob check (it watches for readings running against the ramp).
            val up = planned >= (rampLevel ?: planned.toFloat()).roundToInt()
            if (up != rampUp) { rampUp = up; rampExtreme = null; againstSamples = 0 }
        }
    }

    /** Forget any modeled jump: its ramp, settle hold and arrival wait. */
    private fun clearFeedForward() {
        feedForwardTarget = null
        feedForwardUntil = 0L
        feedForwardArrivalPending = false
        feedForwardDeadline = 0L
        rampLevel = null
        rampExtreme = null
        againstSamples = 0
        // A stop (or anything else that drops the jump) also ends a spin-up wait: the next restart waits afresh.
        waitingTarget = null
        waitSince = 0L
    }

    private fun feedForwardActive(): Boolean =
        clock() < feedForwardUntil || (feedForwardArrivalPending && clock() < feedForwardDeadline)

    private fun averageCadence(reading: BikeSample) {
        if (!pedaling && reading.cadence >= PEDALING_START_RPM) { pedaling = true; pedalingSince = clock(); spinUpDone = false; spinUpSamples.clear() }
        if (reading.cadence < PEDALING_STOP_RPM) pedaling = false
        val previous = cadenceAverage
        val seconds = ((reading.timestamp - cadenceAverageTime) / 1000f).coerceIn(0f, 1f)
        cadenceAverageTime = reading.timestamp
        belowModelSince = if (reading.cadence >= MODEL_MIN_CADENCE || reading.cadence < PEDALING_STOP_RPM) null
            else belowModelSince ?: clock()
        val forgotten = belowModelSince?.let { clock() - it >= LOW_CADENCE_FORGET_MS } == true
        if (forgotten) cadenceForgotten = true
        // After a long low-cadence stretch the rider is spinning up again: restart the spin-up window
        // so a jump is not sized from the first sample above 50 rpm (Fable review: 55 rpm -> level 75).
        if (cadenceForgotten && pedaling && reading.cadence >= MODEL_MIN_CADENCE) {
            cadenceForgotten = false
            pedalingSince = clock()
            spinUpDone = false
            spinUpSamples.clear()
        }
        if (reading.cadence < PEDALING_STOP_RPM) cadenceForgotten = false
        cadenceAverage = when {
            reading.cadence < PEDALING_STOP_RPM -> null
            forgotten -> null
            // The power model is only valid from 50 rpm: slower samples neither feed nor reset the average.
            reading.cadence < MODEL_MIN_CADENCE -> previous
            previous == null -> reading.cadence
            else -> previous + seconds / (CADENCE_AVERAGE_S + seconds) * (reading.cadence - previous)
        }
        checkSpinUpSteady(reading)
    }

    /** Learn watts per level from readings taken after the resistance has been still for a while. */
    private fun learnPowerModel(reading: BikeSample) {
        if (reading.resistance != steadyResistance) {
            steadyResistance = reading.resistance
            steadySince = clock()
            return
        }
        if (clock() - steadySince >= LEARN_SETTLE_MS) powerModel.learn(reading.resistance, reading.power, reading.cadence)
    }

    companion object {
        private const val FITNESS_EQUIPMENT_SOURCE = "ANT+ FE-C"
        const val RESISTANCE_RATE = 3f
        // Most a rise's remembered effort cadence may exceed the current one (rpm): 90 rpm floats to 110 rpm efforts.
        const val RISE_CADENCE_ALLOWANCE = 20f
        /** Re-plan a jump when the live cadence has moved this far from the one it was sized from... */
        const val REPLAN_RPM = 5f
        /** ...and has held within REPLAN_STEADY_RPM for REPLAN_WINDOW_MS. */
        const val REPLAN_STEADY_RPM = 6f
        const val REPLAN_WINDOW_MS = 1500L
        const val REPLAN_WINDOW_SLACK_MS = 300L
        /** The window's two halves agree within this: the cadence has stopped moving. */
        const val REPLAN_SETTLED_RPM = 2f
        /** No re-plan later than this after the target changed (bounds the jump's hold to about 12.5 s). */
        const val REPLAN_MAX_MS = 8000L
        /** A drop re-plans at the cadence the rider had before it only after they've kept it this long. */
        const val REPLAN_HOLD_MS = 4000L
        // Highest level a modeled jump may target; the fit covers levels 18-63.
        const val FEED_FORWARD_MAX_LEVEL = 75
        // Modeled jumps ramp at 15 levels/s by default (345 W reached in about 2.5 s, the motor at its level in
        // about 1.1 s; 10/s felt slow on efforts). How abrupt a jump should feel is a rider preference, so the rate
        // is adjustable (3-20 levels/s) and the overlay's ramp chip steps through RAMP_RATE_PRESETS.
        const val RAMP_RATE_DEFAULT = 15
        const val RAMP_RATE_MIN = 3
        const val RAMP_RATE_MAX = 20
        // Ramp speeds the overlay's ramp chip steps through on each tap, slowest first.
        val RAMP_RATE_PRESETS = intArrayOf(10, 12, 15, 20)
        /** The next preset above [current], wrapping to the slowest; a slider value between presets goes up to the next one. */
        fun nextRampRate(current: Int): Int = RAMP_RATE_PRESETS.firstOrNull { it > current } ?: RAMP_RATE_PRESETS.first()
        const val RAMP_TICK_MS = 100L
        const val RAMP_ECHO_LAG_LEVELS = 5
        // ERG holds within half a resistance level's watts, never less than 3 W.
        const val DEADBAND_LEVEL_FRACTION = .5f
        const val MIN_DEADBAND_WATTS = 3f
        // Watts per level at which the trim gain is as tuned (Nov 21). Kept at 6 with the seed-slope estimate: on a
        // smooth map the old learned-difference estimate gave the same slopes, so the tuned gains are unchanged
        // (9.5 made every trim 1.6x stronger and brought back the Nov 21 hunting at 362 W).
        const val TRIM_REF_WATTS_PER_LEVEL = 6f
        // After a trim step, the reading settles this long before the trim acts again (misses under 2 levels).
        const val TRIM_DWELL_MS = 2500L
        const val TRIM_DWELL_MAX_LEVELS = 2f
        // How long the trim remembers the level it stepped away from, before it may step back on an equal or smaller miss.
        const val TRIM_REVERSAL_MS = 60_000L
        /** A level's miss counts as settled after this long shown (0.4 s report lag, then 1.3 filter time constants)... */
        const val TRIM_SETTLED_MS = 3000L
        /** ...and with the filtered power within half a level of the last second's mean reading (noise averages out). */
        const val TRIM_SETTLED_LEVEL_FRACTION = 0.5f
        const val TRIM_SETTLED_WINDOW_MS = 1000L
        const val CADENCE_AVERAGE_S = 5f
        const val STEADY_AFTER_CHANGE_MS = 8000L
        const val ACK_TIMEOUT_MS = 1500L
        const val ACK_MS_PER_LEVEL = 100L
        const val FEED_FORWARD_MIN_WATTS = 15
        // Hold after arrival while the rider's cadence and the load-cell power settle.
        const val FEED_FORWARD_SETTLE_MS = 4500L
        const val FEED_FORWARD_MAX_MS = 10_000L
        const val LEARN_SETTLE_MS = 2500L
        const val SNAPSHOT_MS = 1000L
        // No modeled jump until the rider has pedaled (40+ rpm) this long: their cadence is still rising.
        const val SPIN_UP_MS = 15_000L
        // ...or less, once cadence has stayed within SPIN_UP_STEADY_RPM (all samples at 50+ rpm) for
        // SPIN_UP_STEADY_MS, after at least SPIN_UP_MIN_MS of pedaling. 4 rpm in 3 s excludes a rider
        // still climbing at more than ~1.3 rpm/s.
        const val SPIN_UP_MIN_MS = 4_000L
        const val SPIN_UP_STEADY_MS = 3_000L
        const val SPIN_UP_STEADY_SLACK_MS = 1_000L
        const val SPIN_UP_STEADY_SAMPLES = 3
        const val SPIN_UP_STEADY_RPM = 4f
        const val PEDALING_START_RPM = 40f
        const val PEDALING_STOP_RPM = 25f
        const val MODEL_MIN_CADENCE = 50f
        // A drop's remembered cadence may sit at most this far below the current average. 8 rpm left
        // drops after 99-102 rpm efforts a level light (riders settle to 88-89 rpm): 10-15 W dips on Nov 2-3.
        // Trade-off: a stale slow memory (a 60 rpm warm-up, then a 95 rpm effort) is now sized for 80 rpm
        // instead of 87, about two levels heavy for the settle hold (never more than the current level);
        // feedback trims it afterwards. The two cases cannot be told apart at the drop.
        const val DROP_CADENCE_ALLOWANCE = 15f
        // A reading this far back against the ramp direction is a knob move, not echo lag: the echo
        // trails but never reverses (0 reversals in 26 ramps on the Oct 31 rides). One level back
        // counts only when it persists for KNOB_AGAINST_RAMP_SAMPLES samples (a boundary blip does not).
        const val KNOB_AGAINST_RAMP_LEVELS = 2
        const val KNOB_AGAINST_RAMP_SAMPLES = 2
        // Continuously below 50 rpm (still pedaling) this long: forget the old cadence average.
        const val LOW_CADENCE_FORGET_MS = 30_000L
        // After a ramp ends, wait this long for the bike to report the goal before falling back to feedback.
        const val ARRIVAL_AFTER_RAMP_MS = 8_500L
        private fun f1(value: Float) = (value * 10f).roundToInt() / 10f
    }

    /** FTMS v1.0.1 control point. Returns the protocol result and optional Machine Status. */
    data class Reply(val result: Int, val status: ByteArray? = null)
    @Synchronized fun procedure(client: String, bytes: ByteArray): Reply {
        val reply = runProcedure(client, bytes)
        trace?.invoke("cmd client=$client bytes=${bytes.joinToString(" ") { "%02X".format(it) }} " +
            describeCommand(bytes) + " result=${reply.result} mode=${state.value.mode}")
        return reply
    }

    private fun describeCommand(bytes: ByteArray): String {
        fun signed(index: Int) = if (bytes.size < index + 2) null
            else ((bytes[index].toInt() and 255) or (bytes[index + 1].toInt() shl 8)).toShort().toInt()
        return when (bytes.firstOrNull()?.toInt()?.and(255)) {
            0 -> "op=request-control"
            1 -> "op=reset"
            4 -> "op=set-resistance level=${signed(1)?.let { it / 10f }}"
            5 -> "op=set-power watts=${signed(1)}"
            7 -> "op=start-resume"
            8 -> "op=stop-pause param=${bytes.getOrNull(1)}"
            0x11 -> "op=sim grade=${signed(3)?.let { it / 100f }} wind=${signed(1)?.let { it / 1000f }}"
            null -> "op=empty"
            else -> "op=${"%02X".format(bytes[0])}"
        }
    }

    private fun runProcedure(client: String, bytes: ByteArray): Reply {
        val op = bytes.firstOrNull()?.toInt()?.and(255) ?: return Reply(3)
        val size = when (op) { 0, 1, 7 -> 1; 8 -> 2; 4, 5 -> 3; 0x11 -> 7; else -> return Reply(2) }
        if (bytes.size != size) return Reply(3)
        if (!supported) return Reply(2)
        if (!fresh()) return Reply(4)
        if (op == 0) {
            if (owner != null && owner != client) return Reply(5)
            disconnectFitnessEquipment()
            owner = client
            return Reply(1)
        }
        if (owner != client) return Reply(5)
        val source = if (client.startsWith("dircon:")) "DirCon" else "Bluetooth"
        fun signed(index: Int) = ((bytes[index].toInt() and 255) or (bytes[index + 1].toInt() shl 8)).toShort().toInt()
        val reply = when (op) {
            1 -> { stop("Reset", releaseControl = false); Reply(1, byteArrayOf(1)) }
            7 -> {
                pausedMode?.let { mode ->
                    requestedResistance = sample!!.resistance.toFloat()
                    expectedResistance = sample!!.resistance
                    previousTick = clock()
                    commandTime = clock()
                    mutableState.value = state.value.copy(mode = mode, shiftOffset = pausedShift,
                        targetResistance = pausedResistance, message = "${mode.name} active")
                }
                pausedMode = null
                Reply(1, byteArrayOf(4))
            }
            8 -> {
                if (bytes[1].toInt() !in 1..2) Reply(3)
                else {
                    val mode = state.value.mode
                    val shift = state.value.shiftOffset
                    val resistance = state.value.targetResistance
                    stop(if (bytes[1].toInt() == 2) "Paused" else "Stopped", releaseControl = false)
                    if (bytes[1].toInt() == 2) { pausedMode = mode; pausedShift = shift; pausedResistance = resistance }
                    Reply(1, byteArrayOf(2, bytes[1]))
                }
            }
            4 -> {
                // Corrected FTMS format: SINT16 in tenths (FTMS TS p6 BV-25-C).
                val level = signed(1)
                if (level % 10 != 0 || !applyTarget(TrainerTarget.Resistance(level / 10), source)) Reply(3) else {
                    Reply(1, byteArrayOf(7) + bytes.copyOfRange(1, 3))
                }
            }
            5 -> {
                val watts = signed(1)
                if (!applyTarget(TrainerTarget.Power(watts), source)) Reply(3) else {
                    Reply(1, byteArrayOf(8) + bytes.copyOfRange(1, 3))
                }
            }
            else -> {
                val params = Simulation.fromFtms(bytes)
                if (applyTarget(params, source)) Reply(1, byteArrayOf(0x12) + bytes.copyOfRange(1, 7)) else Reply(3)
            }
        }
        if (reply.result == 1 && op == 7 && state.value.mode != ControlMode.Manual) {
            mutableState.value = state.value.copy(externalControl = source)
        }
        return reply
    }
}
