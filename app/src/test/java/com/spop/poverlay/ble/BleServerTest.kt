package com.spop.poverlay.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.spop.poverlay.sensor.interfaces.SensorInterface
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class BleServerTest {

    private lateinit var context: Context
    private lateinit var bluetoothManager: BluetoothManager
    private lateinit var sensorInterface: SensorInterface
    private lateinit var timeProvider: FakeTimeProvider
    private lateinit var bleServer: BleServer

    @Before
    fun setup() {
        context = mockk(relaxed = true)
        bluetoothManager = mockk(relaxed = true)
        sensorInterface = mockk(relaxed = true)
        every { sensorInterface.power } returns flowOf(0f)
        every { sensorInterface.cadence } returns flowOf(0f)
        every { sensorInterface.resistance } returns flowOf(0f)
        every { sensorInterface.incline } returns flowOf(0f)
        timeProvider = FakeTimeProvider()
        // Initialize with default time 0
        timeProvider.currentTime = 0
        bleServer = BleServer(context, bluetoothManager, sensorInterface, timeProvider)
    }

    @Test
    fun `initial values are zero`() {
        assertEquals(0L, bleServer.cscCumulativeWheelRev)
        assertEquals(0, bleServer.cscLastWheelEvtTime)
        assertEquals(0, bleServer.cscCumulativeCrankRev)
        assertEquals(0, bleServer.cscLastCrankEvtTime)
    }

    @Test
    fun `updateWheelAndCrankRev updates wheel revs correctly`() {
        // speed 30km/h = 8.333 m/s. 
        // Wheel size 2.127m
        // RPM = (8.333 / 2.127) * 60 = 235.0728 RPM
        // Revs per second = 3.91788
        
        // Advance time by 1 second
        timeProvider.currentTime = 1000
        bleServer.updateWheelAndCrankRev(30f, 0f)
        
        // Expected revs: floor(3.91788) = 3
        assertEquals(3L, bleServer.cscCumulativeWheelRev)
        
        // Residual should be ~0.91788
        
        // Advance time by another 1 second
        timeProvider.currentTime = 2000
        bleServer.updateWheelAndCrankRev(30f, 0f)
        
        // Total elapsed 2s. Total revs should be 3.91788 * 2 = 7.83576
        // floor(7.83576) = 7.
        // Logic: 3 (existing) + floor(residual 0.91788 + new 3.91788) 
        // = 3 + floor(4.83576) = 3 + 4 = 7.
        assertEquals(7L, bleServer.cscCumulativeWheelRev)
    }

    @Test
    fun `updateWheelAndCrankRev updates crank revs correctly`() {
        // Cadence 90 RPM
        // Revs per second = 90 / 60 = 1.5
        
        // Advance 1s
        timeProvider.currentTime = 1000
        bleServer.updateWheelAndCrankRev(0f, 90f)
        
        // Expected: floor(1.5) = 1
        assertEquals(1, bleServer.cscCumulativeCrankRev)
        
        // Residual 0.5
        
        // Advance 1s
        timeProvider.currentTime = 2000
        bleServer.updateWheelAndCrankRev(0f, 90f)
        
        // New delta: 1.5. Total residual: 0.5 + 1.5 = 2.0.
        // Add 2. Total 1 + 2 = 3.
        assertEquals(3, bleServer.cscCumulativeCrankRev)
    }

    @Test
    fun `no updates when speed and cadence are zero`() {
        timeProvider.currentTime = 1000
        bleServer.updateWheelAndCrankRev(0f, 0f)
        assertEquals(0L, bleServer.cscCumulativeWheelRev)
        assertEquals(0, bleServer.cscCumulativeCrankRev)
    }

    @Test
    fun `updates event time correctly`() {
        // Cadence 60 RPM -> 1 rev per second.
        // Period = 1s = 1024 ticks (since unit is 1/1024s)
        
        timeProvider.currentTime = 1000
        bleServer.updateWheelAndCrankRev(0f, 60f)
        
        // 1 rev added.
        // Last event time should increase by Period * 1 = 1024.
        assertEquals(1024, bleServer.cscLastCrankEvtTime)
        
        // Advance another second
        timeProvider.currentTime = 2000
        bleServer.updateWheelAndCrankRev(0f, 60f)
        
        assertEquals(2048, bleServer.cscLastCrankEvtTime)
    }
    
    @Test
    fun `handle event time wrapping`() {
        // Force event time to near limit
        // We can't set it directly as it's private set, but we can fast forward
        // However, simulating 65536 worth of ticks takes a bit of simulated time.
        // 65536 ticks / 1024 ticks/s = 64 seconds at 60rpm.
        
        // Let's do 70 seconds at 60 RPM
        timeProvider.currentTime = 70_000
        bleServer.updateWheelAndCrankRev(0f, 60f)
        
        // 70 revs. 70 * 1024 = 71680 ticks.
        // Wrapped: 71680 % 65536 = 6144
        assertEquals(6144, bleServer.cscLastCrankEvtTime)
    }

    @Test
    fun `concurrent starts cannot overlap GATT server registrations`() {
        mockkStatic(ContextCompat::class)
        every { ContextCompat.checkSelfPermission(context, any()) } returns
            PackageManager.PERMISSION_GRANTED
        val adapter = mockk<BluetoothAdapter>(relaxed = true)
        val advertiser = mockk<BluetoothLeAdvertiser>(relaxed = true)
        every { bluetoothManager.adapter } returns adapter
        every { adapter.state } returns BluetoothAdapter.STATE_ON
        every { adapter.bluetoothLeAdvertiser } returns advertiser
        val activeOpens = AtomicInteger(0)
        val maximumActiveOpens = AtomicInteger(0)
        every { bluetoothManager.openGattServer(context, any()) } answers {
            val active = activeOpens.incrementAndGet()
            maximumActiveOpens.updateAndGet { current -> maxOf(current, active) }
            Thread.sleep(50)
            activeOpens.decrementAndGet()
            null
        }

        try {
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val workers = List(2) {
                Thread {
                    ready.countDown()
                    start.await()
                    bleServer.start()
                }.also { it.start() }
            }

            ready.await()
            start.countDown()
            workers.forEach { it.join() }

            assertEquals(1, maximumActiveOpens.get())
        } finally {
            unmockkStatic(ContextCompat::class)
        }
    }

    @Test
    fun `startup requests Grupetto name before registering GATT`() = withStartupAdapter { adapter ->
        every { adapter.name } returns "PLTN-TTR01"
        every { adapter.setName("Grupetto") } returns true

        bleServer.start()

        verifyOrder {
            adapter.setName("Grupetto")
            bluetoothManager.openGattServer(context, any())
        }
    }

    @Test
    fun `startup leaves an already correct adapter name alone`() = withStartupAdapter { adapter ->
        every { adapter.name } returns "Grupetto"

        bleServer.start()

        verify(exactly = 0) { adapter.setName(any()) }
        verify(exactly = 1) { bluetoothManager.openGattServer(context, any()) }
    }

    @Test
    fun `rejected rename does not prevent BLE startup`() = withStartupAdapter { adapter ->
        every { adapter.name } returns "PLTN-TTR01"
        every { adapter.setName("Grupetto") } returns false

        bleServer.start()

        verify(exactly = 1) { adapter.setName("Grupetto") }
        verify(exactly = 1) { bluetoothManager.openGattServer(context, any()) }
    }

    @Test
    fun `permission revoked during rename does not crash startup`() = withStartupAdapter { adapter ->
        every { adapter.name } returns "PLTN-TTR01"
        every { adapter.setName("Grupetto") } throws SecurityException("Permission revoked")

        bleServer.start()

        verify(exactly = 1) { bluetoothManager.openGattServer(context, any()) }
    }

    private fun withStartupAdapter(test: (BluetoothAdapter) -> Unit) {
        mockkStatic(ContextCompat::class)
        every { ContextCompat.checkSelfPermission(context, any()) } returns PackageManager.PERMISSION_GRANTED
        val adapter = mockk<BluetoothAdapter>(relaxed = true)
        every { bluetoothManager.adapter } returns adapter
        every { adapter.state } returns BluetoothAdapter.STATE_ON
        every { adapter.bluetoothLeAdvertiser } returns mockk(relaxed = true)
        // Stop at GATT registration so these tests don't need real Android services.
        every { bluetoothManager.openGattServer(context, any()) } returns null
        try {
            test(adapter)
        } finally {
            unmockkStatic(ContextCompat::class)
        }
    }

    @Test
    fun `descriptor reads are forwarded to the owning service`() {
        val device = mockk<android.bluetooth.BluetoothDevice>()
        val descriptor = mockk<android.bluetooth.BluetoothGattDescriptor>()
        val service = mockk<BaseBleService>(relaxed = true)
        val uuid = java.util.UUID.fromString("00001818-0000-1000-8000-00805f9b34fb")
        every { descriptor.characteristic.service.uuid } returns uuid
        every { service.service.uuid } returns uuid
        BleServer::class.java.getDeclaredField("registeredServices").apply {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(bleServer) as MutableList<BaseBleService>).add(service)
        }

        bleServer.onDescriptorReadRequest(device, 7, 0, descriptor)

        verify(exactly = 1) { service.onDescriptorReadRequest(device, 7, 0, descriptor) }
    }

    @Test
    fun `service added after client connects receives onConnected`() {
        val device = mockk<android.bluetooth.BluetoothDevice>(relaxed = true)
        every { device.address } returns "AA:BB:CC:DD:EE:FF"
        val gattService = mockk<android.bluetooth.BluetoothGattService>()
        val service = mockk<BaseBleService>(relaxed = true)
        val uuid = java.util.UUID.fromString("00001826-0000-1000-8000-00805f9b34fb")
        every { gattService.uuid } returns uuid
        every { service.service } returns gattService

        val nextService = mockk<BaseBleService>(relaxed = true)
        val gattServer = mockk<BluetoothGattServer>(relaxed = true)
        every { gattServer.addService(any()) } returns true
        BleServer::class.java.getDeclaredField("gattServer").apply {
            isAccessible = true
            set(bleServer, gattServer)
        }
        BleServer::class.java.getDeclaredField("currentlyRegisteringService").apply {
            isAccessible = true
            set(bleServer, service)
        }
        BleServer::class.java.getDeclaredField("servicesToRegister").apply {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(bleServer) as java.util.LinkedList<BaseBleService>).add(nextService)
        }

        try {
            bleServer.onConnectionStateChange(
                device,
                android.bluetooth.BluetoothGatt.GATT_SUCCESS,
                android.bluetooth.BluetoothProfile.STATE_CONNECTED
            )
            verify(exactly = 0) { service.onConnected(device) }

            bleServer.onServiceAdded(android.bluetooth.BluetoothGatt.GATT_SUCCESS, gattService)

            verify(exactly = 1) { service.onConnected(device) }
        } finally {
            bleServer.coroutineContext.cancel()
        }
    }

    @Test
    fun `stop closes GATT server without clearing services first`() {
        val gattServer = mockk<BluetoothGattServer>(relaxed = true)
        BleServer::class.java.getDeclaredField("gattServer").apply {
            isAccessible = true
            set(bleServer, gattServer)
        }

        bleServer.stop()

        verify(exactly = 0) { gattServer.clearServices() }
        verify(exactly = 1) { gattServer.close() }
    }

    @Test
    fun `transmitted resistance follows increases and decreases without smoothing`() = runBlocking {
        val resistance = MutableStateFlow(99f)
        every { sensorInterface.resistance } returns resistance
        every { sensorInterface.speed } returns flowOf(0f)
        withBikePackets { packets ->
            for (level in listOf(99, 100, 99, 1, 0, 100)) {
                resistance.value = level.toFloat()
                val packet = withTimeout(5_000) { packets.receive() }
                val transmitted = (packet[6].toInt() and 0xFF) or
                    ((packet[7].toInt() and 0xFF) shl 8)
                assertEquals("Latest received resistance $level", level, transmitted)
            }
        }
    }

    @Test
    fun `shared BLE and DirCon telemetry forwards overlay watts without another average`() = runBlocking {
        val power = MutableStateFlow(195.5f)
        every { sensorInterface.power } returns power
        every { sensorInterface.speed } returns flowOf(0f)
        withBikePackets { packets ->
            for (watts in listOf(195.5f, 300f, 50f, 0f)) {
                power.value = watts
                val packet = withTimeout(5000) { packets.receive() }
                val transmitted = (packet[8].toInt() and 255) or ((packet[9].toInt() and 255) shl 8)
                assertEquals(com.spop.poverlay.sensor.power.telemetryWatts(watts), transmitted)
            }
        }
    }

    @Test
    fun `BLE and DirCon keep sending the same bike packet only until the sensor deadline`() = runBlocking {
        val rpm = MutableStateFlow(86f)
        every { sensorInterface.cadence } returns rpm
        every { sensorInterface.power } returns flowOf(219.5f)
        every { sensorInterface.resistance } returns flowOf(31f)
        every { sensorInterface.speed } returns flowOf(20f)
        every { sensorInterface.holdReadingsUntilMs } returns 3_000L
        withBikePackets { packets ->
            val expected = FitnessMachineData.encode(86f, 219.5f, 20f, 31f)
            for (ms in listOf(500L, 1_500L, 2_500L)) {
                timeProvider.currentTime = ms
                assertArrayEquals(expected, withTimeout(2_500) { packets.receive() })
            }
            timeProvider.currentTime = 3_000L
            assertNull(withTimeoutOrNull(1_300) { packets.receive() })
            val cranks = bleServer.cscCumulativeCrankRev
            val wheels = bleServer.cscCumulativeWheelRev
            timeProvider.currentTime = 8_000L
            assertNull(withTimeoutOrNull(1_100) { packets.receive() })
            timeProvider.currentTime = 9_000L
            every { sensorInterface.holdReadingsUntilMs } returns 12_000L
            rpm.value = 87f
            assertArrayEquals(FitnessMachineData.encode(87f, 219.5f, 20f, 31f),
                withTimeout(2_500) { packets.receive() })
            // Only a second of riding elapsed after the outage. Do not backfill distance.
            assertTrue(bleServer.cscCumulativeCrankRev - cranks in 1..2)
            assertTrue(bleServer.cscCumulativeWheelRev - wheels in 4L..5L)
        }
    }

    @Test
    fun `BLE and DirCon replace held readings on a genuine zero`() = runBlocking {
        val watts = MutableStateFlow(230f)
        val rpm = MutableStateFlow(90f)
        val speed = MutableStateFlow(20f)
        every { sensorInterface.cadence } returns rpm
        every { sensorInterface.power } returns watts
        every { sensorInterface.resistance } returns flowOf(42f)
        every { sensorInterface.speed } returns speed
        every { sensorInterface.holdReadingsUntilMs } returns 3_000L
        withBikePackets { packets ->
            assertArrayEquals(FitnessMachineData.encode(90f, 230f, 20f, 42f), withTimeout(2_500) { packets.receive() })
            timeProvider.currentTime = 1_500L
            watts.value = 0f
            rpm.value = 0f
            speed.value = 0f
            assertArrayEquals(FitnessMachineData.encode(0f, 0f, 0f, 42f), withTimeout(2_500) { packets.receive() })
        }
    }

    private suspend fun withBikePackets(check: suspend (Channel<ByteArray>) -> Unit) {
        val packets = Channel<ByteArray>(4)
        val service = mockk<BaseBleService>(relaxed = true)
        every { service.onSensorDataUpdated(any(), any(), any(), any(), any()) } answers {
            packets.trySend(FitnessMachineData.encode(arg(0), arg(1), arg(2), arg(3)))
            Unit
        }
        BleServer::class.java.getDeclaredField("registeredServices").apply {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(bleServer) as MutableList<BaseBleService>).add(service)
        }
        try {
            BleServer::class.java.getDeclaredMethod("startSensorDataUpdates").apply { isAccessible = true; invoke(bleServer) }
            check(packets)
        } finally {
            bleServer.coroutineContext.cancel()
            packets.close()
        }
    }

    @Test
    fun `syncTransports preserves active DirCon-only session when BLE remains disabled`() {
        val dirConOnlyField = BleServer::class.java.getDeclaredField("isDirConOnlyStarted").apply {
            isAccessible = true
        }
        val dirConDelegateField = BleServer::class.java.getDeclaredField("dirConDelegate").apply {
            isAccessible = true
        }
        BleServer::class.java.getDeclaredField("registeredServices").apply {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(bleServer) as MutableList<BaseBleService>).add(mockk(relaxed = true))
        }
        val mockDirCon = mockk<com.spop.poverlay.dircon.DirConServer>(relaxed = true)
        dirConDelegateField.set(bleServer, lazyOf(mockDirCon))
        dirConOnlyField.setBoolean(bleServer, true)

        bleServer.syncTransports(bleEnabled = false, dirConEnabled = true)

        verify(exactly = 0) { mockDirCon.stop() }
        org.junit.Assert.assertTrue(dirConOnlyField.getBoolean(bleServer))
        verify(exactly = 0) { sensorInterface.bikeControl?.disconnectTransport(any()) }
    }

    @Test
    fun `syncTransports preserves DirCon-only session when BLE enabled but adapter unavailable`() {
        every { bluetoothManager.adapter } returns null
        val dirConOnlyField = BleServer::class.java.getDeclaredField("isDirConOnlyStarted").apply {
            isAccessible = true
        }
        val dirConDelegateField = BleServer::class.java.getDeclaredField("dirConDelegate").apply {
            isAccessible = true
        }
        BleServer::class.java.getDeclaredField("registeredServices").apply {
            isAccessible = true
            @Suppress("UNCHECKED_CAST")
            (get(bleServer) as MutableList<BaseBleService>).add(mockk(relaxed = true))
        }
        val mockDirCon = mockk<com.spop.poverlay.dircon.DirConServer>(relaxed = true)
        dirConDelegateField.set(bleServer, lazyOf(mockDirCon))
        dirConOnlyField.setBoolean(bleServer, true)

        bleServer.syncTransports(bleEnabled = true, dirConEnabled = true)

        verify(exactly = 0) { mockDirCon.stop() }
        verify(atLeast = 1) { mockDirCon.start() }
        org.junit.Assert.assertTrue(dirConOnlyField.getBoolean(bleServer))
    }
}

class FakeTimeProvider : TimeProvider {
    var currentTime: Long = 0
    override fun elapsedRealtime(): Long = currentTime
}
