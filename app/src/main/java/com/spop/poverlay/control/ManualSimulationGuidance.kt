package com.spop.poverlay.control

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/** Provides a knob target for a manual bike without issuing motor commands. */
class ManualSimulationGuidance(
    initiallyEnabled: Boolean = false,
    initialBaseline: Int = DEFAULT_BASELINE,
    initiallyShowSpeed: Boolean = true,
    initialMassKg: Int = DEFAULT_MASS_KG,
    initiallyUseFlatRoad: Boolean = false,
    initialOfflineParameters: OfflineSimulationParameters = OfflineSimulationParameters(),
) {
    companion object {
        const val DEFAULT_BASELINE = 40
        const val DEFAULT_MASS_KG = 85
        val MASS_RANGE_KG = 20..300
        private const val MPH_TO_MPS = .44704f
    }

    private val mutableTarget = MutableStateFlow<Int?>(null)
    val target = mutableTarget.asStateFlow()
    private val mutableVirtualSpeedMph = MutableStateFlow<Float?>(null)
    val virtualSpeedMph = mutableVirtualSpeedMph.asStateFlow()
    private val mutableOfflineGrade = MutableStateFlow<Float?>(null)
    val offlineGrade = mutableOfflineGrade.asStateFlow()

    @Volatile
    var enabled = initiallyEnabled
        private set

    private var owner: String? = null
    private var hasResistanceReading = false
    private var baseline = initialBaseline.coerceIn(0, 100)
    private var paused = false
    private var terrainOffset: Float? = null
    private var terrain: Simulation? = null
    private var showSpeed = initiallyShowSpeed
    private var useFlatRoad = initiallyUseFlatRoad
    private var offlineParameters = initialOfflineParameters.takeIf { it.isValid } ?: OfflineSimulationParameters()
    private var offlineTerrain = offlineParameters.terrain()
    private var massKg = initialMassKg.coerceIn(MASS_RANGE_KG).toFloat()
    private var speedMps: Float? = null
    private var lastSpeedSampleMs: Long? = null

    @Synchronized
    fun setShowSpeed(shown: Boolean) {
        if (showSpeed == shown) return
        showSpeed = shown
        clearSpeed()
    }

    @Synchronized
    fun setUseFlatRoad(enabled: Boolean) {
        useFlatRoad = enabled
        if (!enabled && terrain == null) clearSpeed()
    }

    @Synchronized
    fun setOfflineParameters(parameters: OfflineSimulationParameters) {
        if (!parameters.isValid) return
        offlineParameters = parameters
        offlineTerrain = parameters.terrain()
    }

    @Synchronized
    fun setMassKg(kg: Int) {
        massKg = kg.coerceIn(MASS_RANGE_KG).toFloat()
    }

    @Synchronized
    fun updateSpeed(
        cadence: Float?,
        speedMph: Float?,
        watts: Float?,
        nowMs: Long,
        resistance: Float? = null,
    ) {
        if (!showSpeed || paused) return
        val liveTerrain = terrain
        val simulation = liveTerrain ?: offlineTerrain.takeIf { useFlatRoad } ?: return
        if (cadence == null || !cadence.isFinite() || cadence < 0f) {
            clearSpeed()
            return
        }

        // Invert the manual target mapping only when the app supplies no terrain.
        val gradeOffset = if (liveTerrain == null && resistance != null && resistance in 0f..100f) {
            (resistance - baseline) / Simulation.RESISTANCE_POINTS_PER_GRADE_PERCENT
        } else 0f
        val previousSpeed = speedMps
        val elapsedSeconds = ((nowMs - (lastSpeedSampleMs ?: nowMs)).coerceIn(0L, 2_000L)) / 1_000f
        val nextSpeed = if (previousSpeed == null) {
            speedMph?.takeIf { cadence > 0f && it.isFinite() && it > 0f }?.times(MPH_TO_MPS) ?: 0f
        } else {
            val riderWatts = watts?.takeIf { cadence > 0f && it.isFinite() && it > 0f } ?: 0f
            simulation.virtualSpeed(
                speedMps = previousSpeed,
                watts = riderWatts,
                massKg = massKg,
                seconds = elapsedSeconds,
                drivetrainEfficiency = if (liveTerrain == null) offlineParameters.drivetrainEfficiency else Simulation.DEFAULT_EFFICIENCY,
                gravity = if (liveTerrain == null) offlineParameters.gravity else Simulation.DEFAULT_GRAVITY,
                gradeOffset = gradeOffset,
            )
        }
        if (!nextSpeed.isFinite()) {
            clearSpeed()
            return
        }
        mutableOfflineGrade.value = if (liveTerrain == null) simulation.grade + gradeOffset else null
        speedMps = nextSpeed
        lastSpeedSampleMs = nowMs
        mutableVirtualSpeedMph.value = nextSpeed / MPH_TO_MPS
    }

    @Synchronized
    internal fun clearSpeed() {
        mutableOfflineGrade.value = null
        speedMps = null
        lastSpeedSampleMs = null
        mutableVirtualSpeedMph.value = null
    }

    @Synchronized
    fun setBaseline(level: Int) {
        baseline = level.coerceIn(0, 100)
        publishTarget()
    }

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        owner = null
        hasResistanceReading = false
        reset()
    }

    @Synchronized
    fun updateResistance(value: Float?) {
        if (!enabled) return
        hasResistanceReading = value != null && value in 0f..100f
        if (!hasResistanceReading) reset()
    }

    @Synchronized
    fun disconnect(client: String) {
        if (owner == client) {
            owner = null
            reset()
        }
    }

    @Synchronized
    fun disconnectTransport(prefix: String) {
        owner?.takeIf { it.startsWith(prefix) }?.let(::disconnect)
    }

    @Synchronized
    fun procedure(client: String, bytes: ByteArray): BikeControl.Reply {
        val opcode = bytes.firstOrNull()?.toInt()?.and(0xff) ?: return BikeControl.Reply(3)
        val size = when (opcode) {
            0, 1, 7 -> 1
            8 -> 2
            0x11 -> 7
            else -> return BikeControl.Reply(2)
        }
        if (bytes.size != size) return BikeControl.Reply(3)
        if (!enabled) return BikeControl.Reply(2)
        if (opcode == 0) {
            if (owner != null && owner != client) return BikeControl.Reply(5)
            owner = client
            return BikeControl.Reply(1)
        }
        if (owner != client) return BikeControl.Reply(5)

        return when (opcode) {
            1 -> {
                reset()
                BikeControl.Reply(1, byteArrayOf(1))
            }
            7 -> {
                paused = false
                publishTarget()
                BikeControl.Reply(1, byteArrayOf(4))
            }
            8 -> {
                val action = bytes[1].toInt()
                if (action !in 1..2) return BikeControl.Reply(3)
                if (action == 2) {
                    paused = true
                    mutableOfflineGrade.value = null
                    mutableTarget.value = null
                    mutableVirtualSpeedMph.value = null
                    lastSpeedSampleMs = null
                } else reset()
                BikeControl.Reply(1, byteArrayOf(2, bytes[1]))
            }
            else -> {
                if (!hasResistanceReading) return BikeControl.Reply(4)
                val simulation = Simulation.fromFtms(bytes)
                mutableOfflineGrade.value = null
                terrain = simulation
                terrainOffset = simulation.resistanceOffset()
                publishTarget()
                BikeControl.Reply(1, byteArrayOf(0x12) + bytes.copyOfRange(1, 7))
            }
        }
    }

    private fun publishTarget() {
        mutableTarget.value = if (paused) null else terrainOffset?.let {
            (baseline + it).coerceIn(0f, 100f).roundToInt()
        }
    }

    private fun reset() {
        paused = false
        terrainOffset = null
        terrain = null
        mutableTarget.value = null
        if (!useFlatRoad) clearSpeed()
    }
}
