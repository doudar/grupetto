package com.spop.poverlay.control

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/** Provides a knob target for a manual bike without issuing motor commands. */
class ManualSimulationGuidance(
    initiallyEnabled: Boolean = false,
    initialBaseline: Int = DEFAULT_BASELINE,
) {
    companion object {
        const val DEFAULT_BASELINE = 40
    }

    private val mutableTarget = MutableStateFlow<Int?>(null)
    val target = mutableTarget.asStateFlow()

    @Volatile
    var enabled = initiallyEnabled
        private set

    private var owner: String? = null
    private var hasResistanceReading = false
    private var baseline = initialBaseline.coerceIn(0, 100)
    private var paused = false
    private var terrainOffset: Float? = null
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
                    mutableTarget.value = null
                } else reset()
                BikeControl.Reply(1, byteArrayOf(2, bytes[1]))
            }
            else -> {
                if (!hasResistanceReading) return BikeControl.Reply(4)
                terrainOffset = Simulation.fromFtms(bytes).resistanceOffset()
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
        mutableTarget.value = null
    }
}
