package com.spop.poverlay.antplus

import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.control.ControlMode
import org.junit.Assert.*
import org.junit.Test

class FitnessEquipmentTest {
    private var now = 0L
    private val writes = mutableListOf<Int>()
    private val control = BikeControl(true, { now }) { writes.add(it); true }
    private val fe = FitnessEquipment(control, page(80), page(81))

    private fun page(number: Int, vararg tail: Int) = ByteArray(8) { -1 }.apply {
        this[0] = number.toByte()
        tail.forEachIndexed { index, value -> this[size - tail.size + index] = value.toByte() }
    }
    private fun sample() = control.acceptSample(BikeSample(230f, 80f, 30, now))
    private fun next() = fe.nextPage(now, 230, 80, 36f, 139)
    private fun request(page: Int, transmissions: Int = 1) = fe.receive(page(70, transmissions, page, 1))
    private fun response(number: Int): ByteArray {
        request(number)
        repeat(8) {
            val frame = next()
            if (frame[0].toInt() == number) return frame
        }
        error("Missing requested page $number")
    }

    @Test fun headUnitSetsPowerResistanceAndPositiveOrNegativeGrade() {
        sample()
        fe.receive(page(49, 0xEB, 3)) // 250.75 watts
        assertEquals(ControlMode.Erg, control.state.value.mode)
        assertEquals(251, control.state.value.targetWatts)
        assertEquals("ANT+ FE-C", control.state.value.externalControl)
        assertArrayEquals(page(71, 49, 0, 0, 255, 255, 0xEB, 3), response(71))
        fe.receive(page(48, 111)) // 55.5% -> level 56
        assertEquals(ControlMode.Resistance, control.state.value.mode)
        assertEquals(56, control.state.value.targetResistance)
        for (grade in listOf(625, -350, 0)) {
            val raw = 20000 + grade
            val command = page(51, raw and 255, raw shr 8, 80)
            fe.receive(command)
            assertEquals(ControlMode.Simulation, control.state.value.mode)
            assertEquals(grade / 100f, control.state.value.targetIncline, .001f)
            assertArrayEquals(command, response(51))
        }
        assertTrue(writes.isEmpty()) // RX only sets targets. The existing bike tick drives the motor.
    }

    @Test fun invalidPacketsAndRequestsNeverTakeControlOrReplaceAnAcceptedGrade() {
        sample()
        assertArrayEquals(page(71), response(71))
        assertArrayEquals(page(54, 7), response(54))
        assertEquals(ControlMode.Manual, control.state.value.mode)
        val grade = page(51, 0x14, 0x50, 255) // +5%
        fe.receive(grade)
        fe.receive(page(50, 51, 145, 85))
        assertEquals(5f, control.state.value.targetIncline, .001f)
        fe.receive(page(51, 0, 200, 255)) // reserved grade
        assertEquals(1, response(71)[3].toInt())
        assertArrayEquals(grade, response(51))
        for (invalid in listOf(page(48, 201), page(49, 99, 0), page(49, 161, 15))) {
            fe.receive(invalid)
            assertEquals(1, response(71)[3].toInt())
        }
        val lastStatus = response(71).copyOf()
        fe.receive(byteArrayOf(48))
        fe.receive(page(63))
        assertArrayEquals(lastStatus, response(71))
        fe.receive(page(51)) // default grade and rolling resistance
        assertEquals(0f, control.state.value.targetIncline, .001f)
    }

    @Test fun staleBikeAndFtmsOwnershipRejectCommandsAndReleaseIsSourceSpecific() {
        fe.receive(page(48, 100))
        assertEquals(3, response(71)[3].toInt())
        sample()
        for (client in listOf("ble:head", "dircon:1")) {
            fe.receive(page(48, 100))
            assertEquals("ANT+ FE-C", control.state.value.externalControl)
            assertEquals(1, control.procedure(client, byteArrayOf(0)).result)
            assertEquals(1, control.procedure(client, byteArrayOf(5, 120, 0)).result)
            fe.receive(page(48, 150))
            assertEquals(3, response(71)[3].toInt())
            control.disconnectFitnessEquipment()
            assertEquals(ControlMode.Erg, control.state.value.mode)
            control.disconnect(client)
        }
        fe.receive(page(48, 100))
        control.disconnectFitnessEquipment()
        assertEquals(ControlMode.Manual, control.state.value.mode)
        now += 1501
        fe.receive(page(49, 144, 1))
        assertEquals(3, response(71)[3].toInt())
        assertNull(control.state.value.externalControl)
    }

    @Test fun trainerTelemetryIncludesMovingTimeDistanceAndInterleavedIdentification() {
        sample()
        assertArrayEquals(page(16, 25, 0, 0, 16, 39, 139, 0x3C), next())
        now = 1000
        assertArrayEquals(page(16, 25, 4, 10, 16, 39, 139, 0x3C), next())
        assertArrayEquals(page(25, 1, 80, 230, 0, 230, 0, 0x30), next())
        assertArrayEquals(page(25, 2, 80, 204, 1, 230, 0, 0x30), next())
        val rest = List(128) { next()[0].toInt() }
        assertEquals(listOf(80, 80), rest.subList(60, 62))
        assertEquals(listOf(81, 81), rest.takeLast(2))
        request(17)
        now += 1000
        control.acceptSample(BikeSample(0f, 0f, 30, now))
        repeat(2) {
            val frame = fe.nextPage(now, 0, 0, 0f, 0)
            if (it == 0) assertArrayEquals(page(16, 25, 4, 10, 0, 0, 255, 0x4C), frame)
            else assertArrayEquals(page(17, 255, 255, 255, 255, 127, 60, 0x40), frame)
        }
    }

    @Test fun requestsInterleaveAndAcknowledgedRepliesRetryUntilConfirmed() {
        request(54, 0x80)
        request(71, 2)
        assertEquals(16, next()[0].toInt())
        assertEquals(54, next()[0].toInt())
        assertTrue(fe.sendAcknowledged)
        fe.ackFinished(false)
        assertEquals(25, next()[0].toInt())
        assertEquals(71, next()[0].toInt())
        assertFalse(fe.sendAcknowledged)
        next()
        assertEquals(54, next()[0].toInt())
        fe.ackFinished(true)
        next()
        assertEquals(71, next()[0].toInt())
        assertTrue(List(8) { next()[0].toInt() }.all { it == 16 || it == 25 })
    }
}
