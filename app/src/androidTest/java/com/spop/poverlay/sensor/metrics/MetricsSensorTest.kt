package com.spop.poverlay.sensor.metrics

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import com.onepeloton.workoutservices.library.core.dto.metrics.MetricsUpdateSource
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.afferfree.client.AfferFree
import org.junit.Assert.*
import org.junit.Test

class MetricsSensorTest {
    private fun update(watts: Double, cadence: Double, resistance: Double?) = Bundle().apply {
        putString("metrics_callback_type_name", "METRICS")
        putParcelable("metrics_update_source", MetricsUpdateSource.Hardware())
        val bike = hashMapOf(
            "power" to hashMapOf("current" to watts),
            "cadence" to hashMapOf("current" to cadence),
        )
        if (resistance != null) bike["resistance"] = hashMapOf("current" to resistance)
        putSerializable("metrics_bike_map", bike)
    }

    private fun MetricsSensor.send(bundle: Bundle) = send { bundle.writeToParcel(it, 0) }

    private fun MetricsSensor.send(writePayload: (Parcel) -> Unit) = callback.send(writePayload)

    private fun IBinder.send(writePayload: (Parcel) -> Unit) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("com.onepeloton.workoutservices.metrics.IMetricsServiceCallback")
            data.writeInt(1)
            writePayload(data)
            assertTrue(transact(1, data, reply, 0))
            reply.readException()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private class Fixture(val send: (IBinder) -> Unit = {}) : Binder() {
        val calls = mutableListOf<Int>()
        val registered = CompletableDeferred<IBinder>()

        init { attachInterface(null, WorkoutMetrics.ACTION) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            calls += code
            data.enforceInterface(WorkoutMetrics.ACTION)
            val callback = checkNotNull(data.readStrongBinder())
            assertEquals(0, data.dataAvail())
            when (code) {
                3 -> { registered.complete(callback); send(callback) }
                4 -> assertTrue(registered.isCompleted)
                else -> fail("Unexpected operation $code")
            }
            checkNotNull(reply).writeNoException()
            return true
        }
    }

    private fun IBinder.treadUpdate(key: String) {
        val event = Bundle().apply {
            putString("metrics_callback_type_name", "METRICS")
            putBundle("metrics_tread_map", Bundle().apply {
                putBundle(key, Bundle().apply { putDouble("current", 0.0) })
            })
        }
        send { event.writeToParcel(it, 0) }
    }

    @Test fun treadmillReportObservesOnlyOneEventAndReleasesTheListener() = runBlocking {
        val service = Fixture { callback ->
            callback.send { update(201.5, 78.0, 41.0).writeToParcel(it, 0) }
            callback.treadUpdate("speed")
            callback.treadUpdate("incline")
        }
        val result = withTimeout(6_000) { observeTreadMetrics(service) }
        assertEquals(listOf(3, 4), service.calls)
        assertTrue(result.outcome, result.outcome.startsWith("3 callbacks · map"))
        assertEquals(TreadFields("missing", "Double", 1), result.fields)
    }

    @Test fun treadmillReportRejectsOtherDescriptorsAndCleansUpCancellation() = runBlocking {
        val wrong = Fixture().apply { attachInterface(null, "other") }
        assertEquals("Unexpected interface", observeTreadMetrics(wrong).outcome)
        assertTrue(wrong.calls.isEmpty())
        val service = Fixture()
        withTimeout(5_000) {
            val job = launch { observeTreadMetrics(service) }
            service.registered.await()
            job.cancelAndJoin()
            assertEquals(listOf(3, 4), service.calls)
            service.registered.await().treadUpdate("speed")
        }
    }

    @Test fun aSilentServiceIsInconclusiveAndUnregistered() = runBlocking {
        val service = Fixture()
        val result = withTimeout(6_000) { observeTreadMetrics(service) }
        assertEquals("No callbacks in 3 s · inconclusive", result.outcome)
        assertNull(result.fields)
        assertEquals(listOf(3, 4), service.calls)
    }

    @Test fun rejectedUpdatesDoNotPublishAndTheNextValidCallbackRecovers() = runBlocking {
        withTimeout(2_000) {
            val sensor = MetricsSensor()
            assertEquals("No callbacks", sensor.waitingReason)
            val firstPower = async(start = CoroutineStart.UNDISPATCHED) { sensor.power.first() }
            val frame = async(start = CoroutineStart.UNDISPATCHED) { sensor.frames.first() }

            sensor.send(update(400.0, 95.0, 55.0).apply { putString("metrics_callback_type_name", "OTHER") })
            assertEquals("No bike data", sensor.waitingReason)
            sensor.send(update(300.0, 85.0, null))
            assertEquals("Invalid bike data", sensor.waitingReason)
            sensor.send(update(240.0, 80.0, 101.0))
            assertEquals("Invalid bike data", sensor.waitingReason)
            sensor.send { it.writeInt(4); it.writeInt(0); it.writeInt(0) } // Invalid Bundle magic.
            assertEquals("Unreadable data", sensor.waitingReason)
            yield()
            assertFalse(firstPower.isCompleted)
            assertFalse(frame.isCompleted)

            sensor.send(update(201.5, 78.0, 41.0))
            assertEquals(201.5f, firstPower.await())
            val packet = frame.await()
            assertEquals(AfferFree.METRICS_SERVICE, packet.getString(AfferFree.SOURCE))
            assertEquals(AfferFree.BIKE, packet.getString(AfferFree.MACHINE))
            assertEquals(201.5, packet.getDouble(AfferFree.WATTS), 0.0)
            assertEquals(78, packet.getInt(AfferFree.RPM))
            assertEquals(41, packet.getInt(AfferFree.RESISTANCE))
            assertFalse(packet.containsKey(AfferFree.TARGET_RESISTANCE))

            sensor.detach()
            sensor.send(update(450.0, 90.0, 55.0))
            assertEquals(201.5f, sensor.power.first())
        }
    }

    @Test fun identicalZeroPowerCallbacksRemainDistinctLiveUpdates() = runBlocking {
        withTimeout(2_000) {
            val sensor = MetricsSensor()
            val readings = async(start = CoroutineStart.UNDISPATCHED) { sensor.power.take(2).toList() }
            repeat(2) {
                sensor.send(update(0.0, 0.0, 30.0))
                yield()
            }
            assertEquals(listOf(0f, 0f), readings.await())
        }
    }

    @Test fun cancellingAQueuedListenerCannotRegisterItAfterUnbinding() = runBlocking {
        val unregisterStarted = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val calls = mutableListOf<Int>()
        val service = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                calls += code
                if (code == 4 && unregisterStarted.complete(Unit)) release.await(5, TimeUnit.SECONDS)
                checkNotNull(reply).writeNoException()
                return true
            }
        }
        withTimeout(5_000) {
            val first = launch { WorkoutMetrics.listen(service) {} }
            try {
                unregisterStarted.await()
                val queued = launch(start = CoroutineStart.UNDISPATCHED) {
                    WorkoutMetrics.listen(service) { fail("Cancelled registration ran") }
                }
                queued.cancelAndJoin()
            } finally {
                release.countDown()
            }
            first.join()
            WorkoutMetrics.listen(service) {}
            assertEquals(listOf(3, 4, 3, 4), calls)
        }
    }
}
