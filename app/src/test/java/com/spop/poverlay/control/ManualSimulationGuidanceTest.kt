package com.spop.poverlay.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManualSimulationGuidanceTest {
    private val guidance = ManualSimulationGuidance(true)
    private val client = "ble:rider"
    private val climb = byteArrayOf(0x11, 0, 0, 0xf4.toByte(), 1, 40, 51)
    private val descent = byteArrayOf(0x11, 0, 0, 12, 254.toByte(), 40, 51)

    @Test
    fun targetUsesFlatRoadBaselineAndDoesNotDriftAsRiderTurnsKnob() {
        guidance.updateResistance(51f)
        assertEquals(1, guidance.procedure(client, byteArrayOf(0)).result)
        assertEquals(1, guidance.procedure(client, climb).result)
        assertEquals(50, guidance.target.value)
        guidance.updateResistance(50f)
        guidance.procedure(client, climb)
        assertEquals(50, guidance.target.value)
        guidance.procedure(client, descent)
        assertEquals(30, guidance.target.value)
    }

    @Test
    fun onlyOwnerCanSetSimulationAndErgIsUnsupported() {
        guidance.setBaseline(97)
        guidance.updateResistance(40f)
        assertEquals(5, guidance.procedure(client, climb).result)
        guidance.procedure(client, byteArrayOf(0))
        assertEquals(5, guidance.procedure("dircon:other", climb).result)
        assertEquals(2, guidance.procedure(client, byteArrayOf(5, 100, 0)).result)
        assertEquals(2, guidance.procedure(client, byteArrayOf(4, 100, 0)).result)
        assertEquals(3, guidance.procedure(client, climb.copyOf(6)).result)
        guidance.procedure(client, climb)
        assertEquals(100, guidance.target.value)
    }

    @Test
    fun changingBaselineUpdatesTargetImmediatelyAndPersistsAcrossTerrainChanges() {
        val flat = byteArrayOf(0x11, 0, 0, 0, 0, 40, 51)
        val downhill = byteArrayOf(0x11, 0, 0, 112, 254.toByte(), 40, 51)
        val custom = ManualSimulationGuidance(initiallyEnabled = true, initialBaseline = 45)
        custom.updateResistance(51f)
        custom.procedure(client, byteArrayOf(0))
        custom.procedure(client, flat)
        assertEquals(45, custom.target.value)
        custom.procedure(client, downhill)
        assertEquals(37, custom.target.value)
        custom.setBaseline(40)
        assertEquals(32, custom.target.value)
        custom.procedure(client, flat)
        assertEquals(40, custom.target.value)
    }

    @Test
    fun pauseResumeAndDisconnectUpdateTheTarget() {
        guidance.updateResistance(40f)
        guidance.procedure(client, byteArrayOf(0))
        guidance.procedure(client, climb)
        guidance.procedure(client, byteArrayOf(8, 2))
        assertNull(guidance.target.value)
        guidance.procedure(client, descent)
        assertNull(guidance.target.value)
        guidance.procedure(client, byteArrayOf(7))
        assertEquals(30, guidance.target.value)
        guidance.disconnectTransport("ble:")
        assertNull(guidance.target.value)
        assertEquals(1, guidance.procedure("dircon:rider", byteArrayOf(0)).result)
    }

    @Test
    fun stopMissingTelemetryAndToggleClearGuidance() {
        guidance.procedure(client, byteArrayOf(0))
        assertEquals(4, guidance.procedure(client, climb).result)
        guidance.updateResistance(40f)
        guidance.procedure(client, climb)
        guidance.procedure(client, byteArrayOf(8, 1))
        assertNull(guidance.target.value)
        guidance.procedure(client, climb)
        guidance.updateResistance(null)
        assertNull(guidance.target.value)
        guidance.updateResistance(30f)
        guidance.procedure(client, climb)
        guidance.setEnabled(false)
        assertNull(guidance.target.value)
        assertEquals(2, guidance.procedure(client, climb).result)
    }
}
