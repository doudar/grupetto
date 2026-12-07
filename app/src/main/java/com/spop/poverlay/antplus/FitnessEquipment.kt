package com.spop.poverlay.antplus

import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.control.ControlMode
import com.spop.poverlay.control.Simulation
import com.spop.poverlay.control.TrainerTarget
import kotlin.math.roundToInt

/** One FE-C channel lifetime. The handler serializes RX, TX and teardown. */
internal class FitnessEquipment(
    private val control: BikeControl,
    private val manufacturer: ByteArray,
    private val product: ByteArray
) {
    private val buffer = ByteArray(8)
    private val status = blankPage(71)
    private var wind = blankPage(50)
    private var track = blankPage(51)
    private var massKg = 85f
    private var slot = 0
    private var events = 0
    private var accumulatedPower = 0
    private var lastTime = -1L
    private var movingMs = 0L
    private var distanceMeters = 0.0

    private class Request(val page: Int, val response: Int) {
        var remaining = response and 127
        val acknowledged = response and 128 != 0
    }
    // Head units can request capabilities and status back-to-back. At most one request
    // per supported page is retained, including a request for repeated transmissions.
    private val requests = LinkedHashMap<Int, Request>()
    private var pendingAck: Request? = null
    var sendAcknowledged = false
        private set

    fun receive(data: ByteArray) {
        if (data.size != 8) return
        val page = data.u8(0)
        when (page) {
            70 -> {
                val requested = data.u8(6)
                if (data.u8(7) == 1 && data.u8(5) != 0 &&
                    requested in requestablePages) requests[requested] = Request(requested, data.u8(5))
                return
            }
            55 -> {
                val user = data.u16(1)
                val bike = data.u16(4) ushr 4
                massKg = (if (user == 65535) 75f else user * .01f) +
                    (if (bike > 1000) 10f else bike * .05f)
                return
            }
        }
        val target = when (page) {
            48 -> data.u8(7).takeIf { it <= 200 }?.let { TrainerTarget.Resistance((it + 1) / 2) }
            49 -> data.u16(6).takeIf { it in 100..4000 }?.let { TrainerTarget.Power((it + 2) / 4) }
            50 -> simulation(data, track)
            51 -> simulation(wind, data)
            else -> return
        }
        val accepted = target != null && control.applyFitnessEquipmentTarget(target)
        if (accepted && page == 50) wind = data.copyOf()
        if (accepted && page == 51) track = data.copyOf()
        status[1] = page.toByte()
        status[2]++
        status[3] = when {
            target == null -> 1 // FAIL (parameter outside supported range)
            accepted -> 0
            else -> 3 // REJECTED (controller busy or bike unavailable)
        }
        status.fill(-1, 4, 8)
        val firstField = when (page) { 48 -> 7; 49 -> 6; else -> 5 }
        data.copyInto(status, firstField, firstField, 8)
    }

    private fun simulation(wind: ByteArray, track: ByteArray): Simulation? {
        val grade = track.u16(5)
        val coefficient = wind.u8(5)
        val drafting = wind.u8(7)
        if ((grade > 40000 && grade != 65535) || (coefficient > 186 && coefficient != 255) ||
            (drafting > 100 && drafting != 255)) return null
        return Simulation(
            wind = if (wind.u8(6) == 255) 0f else (wind.u8(6) - 127) / 3.6f,
            grade = if (grade == 65535) 0f else (grade - 20000) * .01f,
            rolling = if (track.u8(7) == 255) .004f else track.u8(7) * .00005f,
            drag = (if (coefficient == 255) .51f else coefficient * .01f) *
                (if (drafting == 255) 1f else drafting * .01f),
            massKg = massKg
        )
    }

    fun ackFinished(success: Boolean) {
        val sent = pendingAck ?: return
        pendingAck = null
        if (requests[sent.page] !== sent) return
        val finished = if (sent.response == 0x80) success else --sent.remaining == 0
        advanceRequest(sent, finished)
    }

    private fun advanceRequest(sent: Request, finished: Boolean) {
        requests.remove(sent.page)
        if (!finished) requests[sent.page] = sent
    }

    fun nextPage(now: Long, watts: Int, cadence: Int, speedKmh: Float, heartRate: Int): ByteArray {
        val connected = control.state.value.connected
        val moving = connected && cadence > 0
        val feState = when {
            moving -> 0x30 // in use
            movingMs > 0 -> 0x40 // finished or paused
            else -> 0x20 // ready
        }
        val speed = if (connected) (speedKmh / .0036f).roundToInt().coerceIn(0, 65534) else 65535
        val delta = if (lastTime < 0) 0 else (now - lastTime).coerceAtLeast(0)
        lastTime = now
        if (moving) {
            movingMs += delta
            distanceMeters += delta * (speed / 1_000_000.0)
        }
        val currentSlot = slot
        slot = (slot + 1) % 132
        val normalPage = when (currentSlot) {
            64, 65 -> 80
            130, 131 -> 81
            else -> if (currentSlot % 4 < 2) 16 else 25
        }
        // Reserve a slot for replies without starving trainer telemetry or identification.
        val reply = if (currentSlot % 2 == 1 && normalPage < 80 && pendingAck == null && requests.isNotEmpty())
            requests.values.first() else null
        sendAcknowledged = reply?.acknowledged == true
        if (reply != null) {
            if (sendAcknowledged) pendingAck = reply else advanceRequest(reply, --reply.remaining == 0)
        }
        val page = reply?.page ?: normalPage
        buffer.fill(-1)
        buffer[0] = page.toByte()
        when (page) {
            16 -> {
                buffer[1] = 25 // trainer
                buffer[2] = (movingMs / 250).toByte()
                buffer[3] = distanceMeters.toLong().toByte()
                buffer.put16(4, speed)
                buffer[6] = if (heartRate in 1..254) heartRate.toByte() else -1
                buffer[7] = (feState or 0x0C).toByte() // distance and virtual speed
            }
            17 -> {
                buffer.put16(4, 0x7FFF) // bike has no physical incline sensor
                buffer[6] = control.measuredResistance()?.let { (it * 2).toByte() } ?: -1
                buffer[7] = feState.toByte()
            }
            25 -> {
                val power = if (connected) watts.coerceIn(0, 4094) else 4095
                events = (events + 1) and 255
                if (connected) accumulatedPower = (accumulatedPower + power) and 65535
                buffer[1] = events.toByte()
                buffer[2] = if (connected) cadence.coerceIn(0, 254).toByte() else -1
                buffer.put16(3, accumulatedPower)
                buffer.put16(5, power)
                buffer[7] = (feState or (if (control.state.value.mode == ControlMode.Erg) 3 else 0)).toByte()
            }
            50 -> return wind
            51 -> return track
            54 -> buffer[7] = 7 // basic resistance, target power, simulation
            71 -> return status
            80 -> return manufacturer
            81 -> return product
        }
        return buffer
    }

    companion object {
        private val requestablePages = setOf(16, 17, 25, 50, 51, 54, 71, 80, 81)
        private fun blankPage(page: Int) = ByteArray(8) { -1 }.also { it[0] = page.toByte() }
        private fun ByteArray.u8(i: Int) = this[i].toInt() and 255
        private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        private fun ByteArray.put16(i: Int, value: Int) {
            this[i] = value.toByte()
            this[i + 1] = (value ushr 8).toByte()
        }
    }
}
