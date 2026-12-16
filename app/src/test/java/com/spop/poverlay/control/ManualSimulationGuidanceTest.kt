package com.spop.poverlay.control

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualSimulationGuidanceTest {
    private val guidance = ManualSimulationGuidance(true)
    private val client = "ble:rider"
    private val climb = byteArrayOf(0x11, 0, 0, 0xf4.toByte(), 1, 40, 51)
    private val descent = byteArrayOf(0x11, 0, 0, 12, 254.toByte(), 40, 51)

    @Test
    fun flatRoadSpeedIsOptInAndCoastsWithoutAnyFtmsSession() {
        val offline = ManualSimulationGuidance()
        offline.updateSpeed(cadence = 80f, speedMph = 18f, watts = 200f, nowMs = 1000)
        assertNull(offline.virtualSpeedMph.value)

        offline.setUseFlatRoad(true)
        offline.updateSpeed(cadence = 80f, speedMph = 18f, watts = 200f, nowMs = 2000)
        assertEquals(18f, checkNotNull(offline.virtualSpeedMph.value), .001f)
        offline.updateSpeed(cadence = 0f, speedMph = 0f, watts = 0f, nowMs = 3000)
        val coasting = checkNotNull(offline.virtualSpeedMph.value)
        assertTrue(coasting > 0f && coasting < 18f)
        assertNull(offline.target.value)

        offline.setUseFlatRoad(false)
        assertNull(offline.virtualSpeedMph.value)
    }

    @Test
    fun defaultOfflineParametersSettleNear29Point5KphAt150Watts() {
        val parameters = OfflineSimulationParameters()
        assertEquals(.35f, parameters.dragArea, .0001f)
        assertEquals(.214375f, parameters.terrain().drag, .0001f)
        val offline = ManualSimulationGuidance(initiallyUseFlatRoad = true)
        for (second in 0L..120L) {
            offline.updateSpeed(cadence = 80f, speedMph = 0f, watts = 150f, nowMs = second * 1000)
        }
        assertEquals(29.5f, checkNotNull(offline.virtualSpeedMph.value) * 1.609344f, .1f)
    }

    @Test
    fun offlineKnobAdjustsSavedGradeAroundTheConfiguredBaseline() {
        val offline = ManualSimulationGuidance(
            initiallyUseFlatRoad = true,
            initialBaseline = 45,
            initialOfflineParameters = OfflineSimulationParameters(grade = 1f),
        )
        offline.updateSpeed(80f, 15f, 150f, 0L)
        var speed = 15f * .44704f
        var time = 0L
        fun checkGrade(resistance: Float?, expectedGrade: Float) {
            time += 500L
            offline.updateSpeed(80f, 15f, 150f, time, resistance)
            assertEquals(expectedGrade, checkNotNull(offline.offlineGrade.value), .001f)
            speed = OfflineSimulationParameters(grade = expectedGrade).terrain()
                .virtualSpeed(speed, 150f, 85f, .5f)
            assertEquals(speed / .44704f, checkNotNull(offline.virtualSpeedMph.value), .001f)
        }
        checkGrade(45f, 1f)
        checkGrade(51f, 4f)
        checkGrade(39f, -2f)
        offline.setBaseline(39)
        checkGrade(39f, 1f)
        checkGrade(null, 1f)
        checkGrade(Float.NaN, 1f)
        offline.setShowSpeed(false)
        assertNull(offline.offlineGrade.value)
        assertNull(offline.target.value)
    }

    @Test
    fun liveTerrainOverridesOfflineParametersAndDisconnectKeepsMomentum() {
        val offline = OfflineSimulationParameters(
            grade = 8f, windMps = 2f, rollingResistance = .006f, dragArea = .5f,
            airDensity = 1.1f, drivetrainEfficiency = .9f, gravity = 7f,
        )
        guidance.setUseFlatRoad(true)
        guidance.setOfflineParameters(offline)
        guidance.updateSpeed(cadence = 80f, speedMph = 15f, watts = 200f, nowMs = 1000)
        guidance.updateResistance(40f)
        guidance.procedure(client, byteArrayOf(0))
        guidance.procedure(client, descent)
        guidance.updateSpeed(cadence = 0f, speedMph = 0f, watts = 0f, nowMs = 2000, resistance = 60f)
        assertNull(guidance.offlineGrade.value)
        val downhill = checkNotNull(guidance.virtualSpeedMph.value)
        assertTrue(downhill > 15f)
        val liveExpected = Simulation.fromFtms(descent).virtualSpeed(15f * .44704f, 0f, 85f, 1f) / .44704f
        assertEquals(liveExpected, downhill, .001f)

        guidance.disconnect(client)
        assertNull(guidance.target.value)
        guidance.updateSpeed(cadence = 80f, speedMph = 0f, watts = 150f, nowMs = 3000)
        val offlineExpected = offline.terrain().virtualSpeed(
            downhill * .44704f, 150f, 85f, 1f, offline.drivetrainEfficiency, offline.gravity,
        ) / .44704f
        assertEquals(offlineExpected, checkNotNull(guidance.virtualSpeedMph.value), .001f)

        guidance.updateSpeed(cadence = null, speedMph = 0f, watts = 0f, nowMs = 4000)
        assertNull(guidance.virtualSpeedMph.value)
    }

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
    fun simulationSeedsOnceAndKeepsMomentumAcrossCoastingAndPedaling() {
        guidance.updateResistance(40f)
        guidance.procedure(client, byteArrayOf(0))
        guidance.procedure(client, descent)
        guidance.updateSpeed(cadence = 80f, speedMph = 15f, watts = 200f, nowMs = 1000)
        assertEquals(15f, checkNotNull(guidance.virtualSpeedMph.value), .001f)

        guidance.updateSpeed(cadence = 0f, speedMph = 0f, watts = 200f, nowMs = 2000)
        val coastSpeed = checkNotNull(guidance.virtualSpeedMph.value)
        val terrain = Simulation.fromFtms(descent)
        val expectedCoast = terrain.virtualSpeed(15f * .44704f, 0f, 85f, 1f) / .44704f
        assertEquals(expectedCoast, coastSpeed, .001f)
        assertTrue(coastSpeed > 15f)

        guidance.updateSpeed(cadence = 70f, speedMph = 12f, watts = 180f, nowMs = 3000)
        assertTrue(checkNotNull(guidance.virtualSpeedMph.value) > coastSpeed)
        guidance.procedure(client, climb)
        guidance.updateSpeed(cadence = 0f, speedMph = 0f, watts = 0f, nowMs = 4000)
        assertTrue(checkNotNull(guidance.virtualSpeedMph.value) > 12f)
    }

    @Test
    fun showSpeedCanBeDisabledWithoutChangingResistanceTarget() {
        guidance.updateResistance(40f)
        guidance.procedure(client, byteArrayOf(0))
        guidance.procedure(client, climb)
        guidance.updateSpeed(cadence = 80f, speedMph = 15f, watts = 200f, nowMs = 1000)
        guidance.setShowSpeed(false)
        guidance.updateSpeed(cadence = 80f, speedMph = 15f, watts = 200f, nowMs = 2000)
        assertNull(guidance.virtualSpeedMph.value)
        assertEquals(50, guidance.target.value)
        guidance.setShowSpeed(true)
        guidance.updateSpeed(cadence = 80f, speedMph = 13f, watts = 200f, nowMs = 3000)
        assertEquals(13f, checkNotNull(guidance.virtualSpeedMph.value), .001f)
        guidance.procedure(client, byteArrayOf(8, 2))
        assertNull(guidance.virtualSpeedMph.value)
        guidance.procedure(client, byteArrayOf(7))
        guidance.updateSpeed(cadence = 0f, speedMph = 0f, watts = 0f, nowMs = 5000)
        assertEquals(13f, checkNotNull(guidance.virtualSpeedMph.value), .001f)
        guidance.disconnect(client)
        assertNull(guidance.virtualSpeedMph.value)
    }

    @Test
    fun massAffectsAccelerationFromRestAndCoastingCanComeToAStop() {
        val terrain = Simulation.fromFtms(climb)
        val light = terrain.virtualSpeed(0f, 200f, 65f, 1f)
        val heavy = terrain.virtualSpeed(0f, 200f, 100f, 1f)
        assertTrue(light > heavy && heavy > 0f)
        assertEquals(0f, terrain.virtualSpeed(.1f, 0f, 85f, 1f), .001f)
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
