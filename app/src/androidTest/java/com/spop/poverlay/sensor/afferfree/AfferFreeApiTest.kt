package com.spop.poverlay.sensor.afferfree

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PermissionInfo
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.control.ControlMode
import com.spop.poverlay.sensor.interfaces.AfferFreeSensorInterface
import com.spop.poverlay.sensor.interfaces.NATIVE_SOURCE
import com.spop.poverlay.sensor.interfaces.bikeFrame
import com.spop.poverlay.sensor.interfaces.treadFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.afferfree.AfferFreeService
import org.afferfree.Machine
import org.afferfree.Reading
import org.afferfree.client.AfferFree.*
import org.afferfree.client.IAfferFree
import org.afferfree.client.IMetricsListener
import org.junit.Assert.*
import org.junit.Test

class AfferFreeApiTest {
    private var permitted = false
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun enforceCallingOrSelfPermission(permission: String, message: String?) {
            if (!permitted || permission != "$packageName.permission.CONTROL_BIKE_RESISTANCE") {
                throw SecurityException(permission)
            }
        }
    }
    private val trainer = BikeControl(true, SystemClock::elapsedRealtime) { fail("Unexpected direct write"); false }
    private fun api(usb: Boolean = false) =
        AfferFreeApi(context, usb, trainer, CoroutineScope(Dispatchers.Unconfined)) { "Waiting" }.also { it.enable() }

    private class Listener : IMetricsListener.Stub() {
        val packets = mutableListOf<Bundle>()
        var losses = 0
        override fun onMetrics(sample: Bundle) { packets.add(sample) }
        override fun onDisconnected() { losses++ }
    }

    @Suppress("DEPRECATION")
    @Test fun onlyThePublicServiceResolvesClientActionsAndControlNeedsConsent() {
        val pm = context.packageManager
        val pkg = context.packageName
        for (action in listOf(ACTION_EQUIPMENT, ACTION_USB, IAfferFree.DESCRIPTOR)) {
            val target = checkNotNull(pm.resolveService(Intent(action).setPackage(pkg), 0)).serviceInfo
            assertEquals(AfferFreeProviderService::class.java.name, target.name)
            assertTrue(target.exported)
            assertEquals("$pkg.permission.AFFERFREE", target.permission)
        }
        val control = pm.getPermissionInfo("$pkg.permission.CONTROL_BIKE_RESISTANCE", 0)
        assertEquals(PermissionInfo.PROTECTION_DANGEROUS, control.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE)
        assertFalse(pm.getServiceInfo(ComponentName(context, AfferFreeService::class.java), 0).exported)
    }

    @Test fun embeddedBikePlusProvidesOneCoherentFrameAndKeepsTargetFeedback() = runBlocking {
        val sensor = AfferFreeSensorInterface(Machine.PLUS, share = true)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { sensor.frames.first() }
        val at = SystemClock.elapsedRealtime() - 50
        sensor.publish(Reading(212.5f, 80f, 37, actualResistance = 35, motorPosition = 2260,
            receivedMs = at, powerMode = 1, targetWatts = 265, powerTargetResistance = 36.5f,
            motorDriverId = 0, loadCellId = 255))
        val sample = withTimeout(1_000) { pending.await() }
        assertEquals(USB, sample.getString(SOURCE))
        assertEquals(BIKE_PLUS, sample.getString(MACHINE))
        assertEquals(212.5, sample.getDouble(WATTS), 0.0)
        assertEquals(80, sample.getInt(RPM))
        assertEquals(35, sample.getInt(RESISTANCE))
        assertEquals(37, sample.getInt(TARGET_RESISTANCE))
        assertEquals(2260, sample.getInt(MOTOR_POSITION))
        assertEquals(at, sample.getLong(RECEIVED_MS))
        assertEquals(265, sample.getInt(TARGET_WATTS))
        assertEquals(36.5f, sample.getFloat(POWER_TARGET_RESISTANCE), 0f)
        assertEquals(1, sample.getInt(POWER_MODE))
        assertEquals(0, sample.getInt(MOTOR_DRIVER_ID, -1))
        assertEquals(255, sample.getInt(LOAD_CELL_ID))
        assertEquals(37f, sensor.resistance.first())
    }

    @Test fun latestAndCallbacksAreIndependentAndOnlyLiveSamplesAreReturned() {
        val api = api()
        val listener = Listener()
        assertEquals("Waiting", api.connectionError)
        api.publish(bikeFrame(SENSOR_DATA, 0f, 0, 31))
        api.subscribe(listener)
        api.subscribe(listener)
        assertTrue(listener.packets.isEmpty())
        api.publish(bikeFrame(SENSOR_DATA, 188.5f, 70, 31, adc = 675))
        assertNull(api.connectionError)
        assertEquals(675, listener.packets.single().getInt(ADC))
        listener.packets.single().clear()
        api.latest!!.clear()
        assertEquals(188.5, api.latest!!.getDouble(WATTS), 0.0)
        api.publish(bikeFrame(SENSOR_DATA, 0f, 0, 31, received = SystemClock.elapsedRealtime() - 1001))
        api.publish(null)
        assertNull(api.latest)
        assertEquals(1, listener.losses)
        api.publish(bikeFrame(NATIVE_SOURCE, 0f, 0, 0))
        assertEquals(2, listener.packets.size)
        api.disable()
        assertEquals(2, listener.losses)
        assertNull(api.latest)
        assertThrows(IllegalStateException::class.java) { api.subscribe(listener) }
        api.enable()
        api.publish(bikeFrame(USB, 0f, 0, 25))
        assertEquals(2, listener.packets.size)
    }

    @Test fun disablingBeforeTheFirstReadingNotifiesOnlyCurrentSubscribersOnce() {
        val api = api()
        val waiting = Listener()
        val removed = Listener()
        api.subscribe(waiting)
        api.subscribe(removed)
        api.unsubscribe(removed)

        api.disable()
        api.disable()

        assertEquals(1, waiting.losses)
        assertEquals(0, removed.losses)
        assertTrue(waiting.packets.isEmpty())
    }

    @Test fun disablingAfterSensorLossNotifiesBothExistingAndNewSubscribers() {
        val api = api()
        val riding = Listener()
        api.subscribe(riding)
        api.publish(bikeFrame(USB, 175f, 70, 31))
        api.publish(null)
        assertEquals(1, riding.losses)
        val waiting = Listener()
        api.subscribe(waiting)

        api.disable()

        assertEquals(2, riding.losses)
        assertEquals(1, waiting.losses)
    }

    @Test fun usbContractNeverRelaysSensorDataOrNativeReadings() {
        val api = api(usb = true)
        val listener = Listener()
        api.subscribe(listener)
        api.publish(bikeFrame(NATIVE_SOURCE, 175f, 65, 35))
        api.publish(bikeFrame(SENSOR_DATA, 175f, 65, 35))
        assertNull(api.latest)
        assertTrue(listener.packets.isEmpty())
        api.publish(treadFrame(USB, 53, 25, 61, 30, 120, 125, 44, 1, 1))
        val frame = listener.packets.single()
        assertEquals(TREAD, frame.getString(MACHINE))
        assertEquals(5.3, frame.getDouble(SPEED_MPH), 0.0)
        assertEquals(3.0, frame.getDouble(TARGET_GRADE_PERCENT), 0.0)
        assertEquals(12.5, frame.getDouble(MAX_GRADE_PERCENT), 0.0)
        assertEquals(1, frame.getInt(SAFETY_KEY))
        assertFalse(frame.containsKey(TREAD_LOCKED))
        assertFalse(frame.containsKey(WATTS))
        api.publish(bikeFrame(SENSOR_DATA, 0f, 0, 31))
        assertEquals(1, listener.losses)
        assertNull(api.latest)
    }

    @Test fun onlyAPermittedSubscriberWithFreshBikePlusDataCanRequestResistance() {
        val api = api()
        val listener = Listener()
        trainer.acceptSample(BikeSample(200f, 70f, 40, SystemClock.elapsedRealtime()))
        assertThrows(SecurityException::class.java) { api.setResistance(45) }
        permitted = true
        assertThrows(IllegalStateException::class.java) { api.setResistance(45) }
        api.subscribe(listener)
        api.publish(bikeFrame(SENSOR_DATA, 200f, 70, 40))
        assertThrows(IllegalStateException::class.java) { api.setResistance(45) }
        api.publish(bikeFrame(USB, 200f, 70, 39, 40, 314, 202))
        val frame = api.latest!!
        assertEquals(39, frame.getInt(RESISTANCE))
        assertEquals(40, frame.getInt(TARGET_RESISTANCE))
        assertEquals(314, frame.getInt(MOTOR_POSITION))
        assertEquals(202, frame.getInt(TARGET_WATTS))
        assertThrows(IllegalArgumentException::class.java) { api.setResistance(101) }
        assertThrows(IllegalStateException::class.java) { api.setResistance(45) }
        api.publish(bikeFrame(USB, 200f, 70, 39, 40, 314).apply { putInt(POWER_MODE, 255) })
        assertThrows(IllegalStateException::class.java) { api.setResistance(45) }
        assertEquals(ControlMode.Manual, trainer.state.value.mode)
        api.publish(bikeFrame(USB, 200f, 70, 39, 40, 314).apply { putInt(POWER_MODE, 0) })
        api.setResistance(45)
        assertEquals(45, trainer.state.value.targetResistance)
        api.unsubscribe(listener)
        assertEquals(ControlMode.Manual, trainer.state.value.mode)
        assertThrows(IllegalStateException::class.java) { api.setResistance(46) }
        api.subscribe(listener)
        api.setResistance(46)
        api.disable()
        assertEquals(ControlMode.Manual, trainer.state.value.mode)
    }

    @Test fun otherCommandsNeverReachHardware() {
        val api = api()
        permitted = true
        assertThrows(UnsupportedOperationException::class.java) { api.setTargetPower(150) }
        assertThrows(UnsupportedOperationException::class.java) { api.stopTargetPower() }
        assertThrows(UnsupportedOperationException::class.java) { api.setMotorPosition(250) }
        assertThrows(UnsupportedOperationException::class.java) { api.homeMotor() }
        assertThrows(UnsupportedOperationException::class.java) { api.calibrateBike() }
        assertThrows(UnsupportedOperationException::class.java) { api.setSpeed(25) }
        assertThrows(UnsupportedOperationException::class.java) { api.setIncline(5) }
        assertThrows(UnsupportedOperationException::class.java) { api.stopBelt() }
    }

    @Test fun losingAnotherBindingWithTheSameCallbackDoesNotStopTheOwner() {
        val equipment = api()
        val usb = api(usb = true)
        val listener = Listener()
        permitted = true
        trainer.acceptSample(BikeSample(200f, 70f, 40, SystemClock.elapsedRealtime()))
        for (binding in listOf(equipment, usb)) {
            binding.subscribe(listener)
            binding.publish(bikeFrame(USB, 200f, 70, 39, 40))
        }
        equipment.setResistance(45)
        assertThrows(IllegalStateException::class.java) { usb.setResistance(55) }
        usb.disable()
        assertEquals(45, trainer.state.value.targetResistance)
        equipment.publish(null)
        assertEquals(ControlMode.Manual, trainer.state.value.mode)
    }
}
