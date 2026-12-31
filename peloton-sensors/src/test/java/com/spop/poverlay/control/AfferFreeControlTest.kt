package com.spop.poverlay.control

import org.junit.Assert.*
import org.junit.Test

class AfferFreeControlTest {
    private var now = 1000L
    private val writes = mutableListOf<Int>()
    private val trainer = BikeControl(true, { now }) { writes.add(it) }
    private val client = AfferFreeClient(1)
    private fun sample() = trainer.acceptSample(BikeSample(175f, 75f, 25, now))

    @Test fun resistanceRequiresLiveDataAndUsesExistingRampAndDisconnect() {
        assertFalse(trainer.requestAfferFreeResistance(client, 45))
        sample()
        assertFalse(trainer.requestAfferFreeResistance(client, -1))
        assertFalse(trainer.requestAfferFreeResistance(client, 101))
        assertTrue(trainer.requestAfferFreeResistance(client, 45))
        assertEquals("AfferFree", trainer.state.value.externalControl)
        assertTrue(writes.isEmpty())
        now += 250
        sample()
        trainer.tick()
        assertEquals(listOf(26), writes)
        assertFalse(trainer.requestAfferFreeResistance(AfferFreeClient(2), 40))
        trainer.disconnectAfferFree(AfferFreeClient(2))
        assertEquals(ControlMode.Resistance, trainer.state.value.mode)
        trainer.disconnectAfferFree(client)
        assertEquals(ControlMode.Manual, trainer.state.value.mode)
        now += 1501
        assertFalse(trainer.requestAfferFreeResistance(client, 45))
    }

    @Test fun rideControlTakesPriorityAndClientDisconnectLeavesItAlone() {
        sample()
        assertTrue(trainer.requestAfferFreeResistance(client, 45))
        assertTrue(trainer.localErg(200))
        assertFalse(trainer.requestAfferFreeResistance(client, 50))
        trainer.disconnectAfferFree(client)
        assertEquals(ControlMode.Erg, trainer.state.value.mode)
        trainer.stop()
        assertTrue(trainer.applyFitnessEquipmentTarget(TrainerTarget.Power(210)))
        assertFalse(trainer.requestAfferFreeResistance(client, 50))
        trainer.disconnectFitnessEquipment()
        assertTrue(trainer.requestAfferFreeResistance(client, 50))
        assertEquals(1, trainer.procedure("ble", byteArrayOf(0)).result)
        assertEquals(ControlMode.Manual, trainer.state.value.mode)
        assertFalse(trainer.requestAfferFreeResistance(client, 45))
        trainer.disconnect("ble")
        assertTrue(trainer.requestAfferFreeResistance(client, 0))
        trainer.acceptSample(null)
        sample()
        assertEquals(ControlMode.Manual, trainer.state.value.mode)
        assertTrue(trainer.requestAfferFreeResistance(AfferFreeClient(2), 100))
    }
}
