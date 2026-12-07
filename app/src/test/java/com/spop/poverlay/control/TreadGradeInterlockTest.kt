package com.spop.poverlay.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TreadGradeInterlockTest {
    private var now = 10_000L
    private var packet = 100L
    private var writes = 0
    private val gate = TreadGradeInterlock { now }
    private val control = TreadGradeControl(125, 5) { gate.submit { writes++; true } }

    @Test fun localAndRemoteAllowOnlyExplicitUnlockedAndInserted() {
        assertFalse(control.localGrade(35))
        control.decide(requireNotNull(control.beginRequest("ble:a")), true)
        assertEquals(1, control.procedure("ble:a", byteArrayOf(0)).result)
        for (lock in listOf(-1, 0, 1, 2)) for (key in listOf(-1, 0, 1, 2)) {
            gate.sample(++packet, lock, key)
            val allowed = lock == 0 && key == 1
            assertEquals(allowed, control.localGrade(35))
            val reply = control.procedure("ble:a", byteArrayOf(3, 35, 0))
            assertEquals(if (allowed) 1 else 4, reply.result)
        }
        assertEquals(2, writes)
    }

    @Test fun lockNotificationOverridesQueuedTelemetryAndUnlockNeedsBothFieldsAgain() {
        gate.sample(++packet, 0, 1)
        gate.lockChanged(1)
        gate.sample(++packet, 0, 1)
        assertFalse(control.localGrade(35))
        gate.lockChanged(-1)
        gate.sample(++packet, 0, 1)
        assertFalse(control.localGrade(35))
        gate.lockChanged(0)
        assertFalse(control.localGrade(35))
        gate.sample(++packet, 0, 0)
        assertFalse(control.localGrade(35))
        gate.sample(++packet, 0, 1)
        assertTrue(control.localGrade(35))
        assertEquals(1, writes)
    }

    @Test fun staleRepeatedInvalidatedAndDisconnectedSamplesNeverSubmit() {
        gate.sample(++packet, 0, 1)
        now += 1500
        assertFalse(control.localGrade(35))
        gate.sample(packet, 0, 1)
        assertFalse(control.localGrade(35))
        gate.sample(++packet, 0, 1)
        gate.invalidate()
        assertFalse(control.localGrade(35))
        gate.sample(++packet, 0, 1)
        gate.close()
        gate.sample(++packet, 0, 1)
        assertFalse(control.localGrade(35))
        assertEquals(0, writes)
    }
}
