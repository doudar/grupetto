package com.spop.poverlay.sensor

import com.spop.poverlay.sensor.interfaces.DeadSensorInterface
import com.spop.poverlay.sensor.interfaces.DummySensorInterface
import com.spop.poverlay.sensor.v1new.SERVICE_ACTION as V1_SERVICE_ACTION
import com.spop.poverlay.sensor.v2.SERVICE_ACTION as V2_SERVICE_ACTION
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanRoomSensorsTest {

    @Test
    fun deadSensorInterfaceEmitsNothing() = runBlocking {
        val sensor = DeadSensorInterface()
        assertTrue(sensor.power.toList().isEmpty())
        assertTrue(sensor.cadence.toList().isEmpty())
        assertTrue(sensor.resistance.toList().isEmpty())
    }

    @Test
    fun dummySensorInterfaceRampsPowerAndOscillatesCadenceAndResistance() = runBlocking {
        val sensor = DummySensorInterface()
        val power = sensor.power.take(4).toList()
        val cadence = sensor.cadence.take(3).toList()
        val resistance = sensor.resistance.take(3).toList()

        assertEquals(listOf(0f, 4f, 8f, 12f), power)
        assertEquals(3, cadence.size)
        assertTrue(cadence.all { it in 0f..150f })
        assertEquals(3, resistance.size)
        assertTrue(resistance.all { it in 0f..100f })
    }

    @Test
    fun serviceActionsMatchPelotonBinderDescriptors() {
        assertEquals("com.onepeloton.affernetservice.IV1Interface", V1_SERVICE_ACTION)
        assertEquals("com.onepeloton.affernetservice.IBikeInterface", V2_SERVICE_ACTION)
    }
}
