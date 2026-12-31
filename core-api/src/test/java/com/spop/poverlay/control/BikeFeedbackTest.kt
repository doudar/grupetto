package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test

class BikeFeedbackTest {
    private var now = 10_000L
    private val writes = mutableListOf<Int>()
    private val control = BikeControl(true, { now }) { writes.add(it) }
    private val owner = AfferFreeClient(1)

    private fun reading(target: Int = 35, actual: Int = 33, position: Int? = 2504) =
        BikeSample(210f, 82f, target, now, actual, position)

    private fun feedback(target: Int = 35, actual: Int = 33, position: Int? = 2504) {
        now += 200
        control.acceptSample(reading(target, actual, position))
        control.tick()
    }

    @Test fun measuredLevelCanLagTargetAndPositionCanMoveWithoutAWholeLevelChange() {
        feedback()
        assertEquals(33, control.measuredResistance())
        assertEquals(35, control.state.value.targetResistance)
        assertTrue(control.requestAfferFreeResistance(owner, 36))
        feedback()
        assertEquals(listOf(36), writes)
        repeat(12) { feedback(36, 34, 2504 + it * 8) }
        assertEquals(34, control.measuredResistance())
        assertEquals(ControlMode.Resistance, control.state.value.mode)
        assertEquals(listOf(36), writes)
        // Actual position changing does not excuse an unexpected knob target.
        repeat(12) { feedback(25, 34, 2600) }
        assertEquals(ControlMode.Manual, control.state.value.mode)
        assertEquals(listOf(36), writes)
    }

    @Test fun aPositionChangeCannotAcknowledgeAMissingResistanceEcho() {
        feedback()
        assertTrue(control.requestAfferFreeResistance(owner, 36))
        repeat(20) { feedback(35, 35, 2504 + it * 8) }
        assertEquals(listOf(36), writes)
        assertEquals(ControlMode.Manual, control.state.value.mode)
    }

    @Test fun invalidFutureAndStaleObservationsCannotRearmWhenTimeCatchesUp() {
        for (offset in listOf(-1501L, 100L)) {
            control.acceptSample(reading().copy(timestamp = now + offset))
            now += 100
            assertFalse(control.requestAfferFreeResistance(owner, 40))
            assertNull(control.measuredResistance())
        }
        control.acceptSample(reading(actual = 101))
        assertFalse(control.requestAfferFreeResistance(owner, 40))
        assertTrue(writes.isEmpty())
    }

    @Test fun aProviderChangeOrPowerModeDropsOwnershipAndAnyOutstandingRamp() {
        for (reason in listOf(null, reading().copy(powerMode = 1, targetWatts = 210),
                reading().copy(powerMode = 255), reading().copy(targetWatts = 200))) {
            feedback()
            assertTrue(control.requestAfferFreeResistance(owner, 56))
            assertFalse(control.requestAfferFreeResistance(AfferFreeClient(1), 30))
            feedback()
            val before = writes.size
            assertTrue(before > 0)
            control.acceptSample(reason?.copy(timestamp = now))
            assertFalse(control.requestAfferFreeResistance(owner, 45))
            repeat(12) { feedback(22, 21, null) }
            assertEquals(before, writes.size)
            assertEquals(ControlMode.Manual, control.state.value.mode)
            assertNull(control.state.value.externalControl)
            assertTrue(control.requestAfferFreeResistance(AfferFreeClient(1), 23))
            control.acceptSample(null)
        }
    }
}
