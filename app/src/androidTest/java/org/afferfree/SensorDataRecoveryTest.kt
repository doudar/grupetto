package org.afferfree

import androidx.test.filters.SdkSuppress
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.afferfree.client.AfferFree
import org.junit.Assert.*
import org.junit.Test

@SdkSuppress(minSdkVersion = 24)
class SensorDataRecoveryTest {
    private fun afterDrop(service: SensorDataTest.Fake) = runBlocking {
        val reader = AfferFreeReader(Machine.BIKE, { SensorDataLink(service) }) { error("Unexpected USB open") }
        val events = withTimeout(5_000) { reader.events.take(2).toList() }
        assertEquals(1, service.bindings)
        assertEquals(1, service.releases)
        assertEquals(Reading(219.5f, 86f, 31, source = AfferFree.SENSOR_DATA, adc = 556), events.first())
        events.last()
    }

    @Test fun missingAdcDiscardsTheWholeRoundAndRecoversOnTheSameBinding() {
        val service = SensorDataTest.Fake(SensorDataTest.Mode.LOST_ADC)
        assertEquals(Reading(219.5f, 87f, 31, source = AfferFree.SENSOR_DATA, adc = 556), afterDrop(service))
        assertEquals(12, service.ids.distinct().size)
    }

    @Test fun outOfRangeSampleIsDiscardedWithoutReopeningTheSensor() {
        val service = SensorDataTest.Fake(SensorDataTest.Mode.OUT_OF_RANGE)
        assertEquals(Reading(219.5f, 86f, 31, source = AfferFree.SENSOR_DATA, adc = 556), afterDrop(service))
        assertEquals(12, service.ids.distinct().size)
    }

    @Test fun lostBindingDoesNotRetryOnADeadMessenger() {
        val service = SensorDataTest.Fake(SensorDataTest.Mode.LOST_BINDING)
        val failure = afterDrop(service) as Waiting
        assertEquals(1, failure.failedSensorRounds)
        assertTrue(failure.reason.contains("binding lost"))
    }

    @Test fun repeatedTimeoutClosesTheSessionAndReportsTheFailure() {
        val service = SensorDataTest.Fake(SensorDataTest.Mode.REPEATED_TIMEOUT)
        val failure = afterDrop(service) as Waiting
        assertEquals(2, failure.failedSensorRounds)
        assertTrue(failure.reason.contains("No SensorData reply"))
        // The next attempt starts with cadence alone instead of queueing four more commands.
        assertEquals(9, service.commands.size)
    }
}
