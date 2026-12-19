package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test

class TreadGradeControlTest {
    private val applied = mutableListOf<Int>()
    private val control = TreadGradeControl(125, 5, applied::add)
    private fun command(client: String, vararg bytes: Int) =
        control.procedure(client, ByteArray(bytes.size) { bytes[it].toByte() }).result

    private fun approve(client: String) = control.decide(requireNotNull(control.beginRequest(client)), true)

    @Test fun approvalIsBoundToThePendingConnectionAndEndsWhenTheRunnerStops() {
        val first = requireNotNull(control.beginRequest("ble:a#1"))
        assertNull(control.beginRequest("dircon:b"))
        assertEquals(5, command(first.client, 3, 35, 0))
        control.disconnect(first.client)
        val second = requireNotNull(control.beginRequest("ble:a#2"))
        control.decide(first, true)
        assertNull(control.controller.value)
        control.decide(second, false)
        assertNull(control.controller.value)
        approve(second.client)
        assertEquals(5, command(first.client, 3, 35, 0))
        assertEquals(1, command(second.client, 3, 35, 0))
        control.beltMoving(true)
        control.beltMoving(false)
        assertEquals(5, command(second.client, 3, 35, 0))
        assertEquals(listOf(35), applied)
    }

    @Test fun approvedReadOnlyTreadRejectsPhysicalGrade() {
        val readOnly = TreadGradeControl(125, 5)
        val request = requireNotNull(readOnly.beginRequest("dircon:/192.0.2.1:4000#test"))
        assertEquals("DirCon · 192.0.2.1:4000", request.label)
        readOnly.decide(request, true)
        assertEquals(2, readOnly.procedure(request.client, byteArrayOf(3, 35, 0)).result)
        assertFalse(readOnly.localGrade(35))
    }

    @Test fun invalidOrUnsupportedTargetsNeverChangeGrade() {
        approve("ble:a")
        assertEquals(1, command("ble:a", 0))
        assertEquals(3, command("ble:a", 3, 5))
        assertEquals(3, command("ble:a", 3, 255, 255))
        assertEquals(3, command("ble:a", 3, 130, 0))
        assertEquals(3, command("ble:a", 3, 11, 0))
        for (opcode in listOf(2, 4, 5, 0x11)) assertEquals(2, command("ble:a", opcode, 10, 0))
        assertFalse(control.localGrade(-5))
        assertTrue(applied.isEmpty())
    }

    @Test fun disconnectReleasesOnlyTheOwningSessionAndPauseNeverReplaysATarget() {
        assertEquals(5, command("ble:a", 3, 5, 0))
        approve("ble:a")
        assertEquals(1, command("ble:a", 0))
        assertEquals(5, command("dircon:b", 0))
        assertEquals(1, command("ble:a", 3, 125, 0))
        assertEquals(1, command("ble:a", 8, 2))
        assertEquals(4, command("ble:a", 3, 0, 0))
        assertEquals(1, command("ble:a", 7))
        control.disconnect("ble:other")
        control.disconnectTransport("dircon:")
        assertEquals(5, command("dircon:b", 0))
        control.disconnectTransport("ble:")
        approve("dircon:b")
        assertEquals(1, command("dircon:b", 0))
        assertEquals(1, command("dircon:b", 3, 0, 0))
        assertEquals(listOf(125, 0), applied)
    }

    @Test fun rejectedWriteReportsFailureWithoutTargetChangedStatus() {
        val rejected = TreadGradeControl(125, 5) { false }
        rejected.decide(requireNotNull(rejected.beginRequest("ble:a")), true)
        val reply = rejected.procedure("ble:a", byteArrayOf(3, 35, 0))
        assertEquals(4, reply.result)
        assertNull(reply.status)
    }
}
