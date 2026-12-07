package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test

class TreadGradeControlTest {
    private val applied = mutableListOf<Int>()
    private val control = TreadGradeControl(125, 5, applied::add)
    private fun command(client: String, vararg bytes: Int) =
        control.procedure(client, ByteArray(bytes.size) { bytes[it].toByte() }).result

    @Test fun invalidOrUnsupportedTargetsNeverChangeGrade() {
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
        assertEquals(1, command("dircon:b", 0))
        assertEquals(1, command("dircon:b", 3, 0, 0))
        assertEquals(listOf(125, 0), applied)
    }

    @Test fun rejectedWriteReportsFailureWithoutTargetChangedStatus() {
        val rejected = TreadGradeControl(125, 5) { false }
        rejected.procedure("ble:a", byteArrayOf(0))
        val reply = rejected.procedure("ble:a", byteArrayOf(3, 35, 0))
        assertEquals(4, reply.result)
        assertNull(reply.status)
    }
}
