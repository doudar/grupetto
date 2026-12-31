package com.spop.poverlay.ble

import com.spop.poverlay.sensor.heartrate.HeartRateManager
import com.spop.poverlay.sensor.heartrate.HeartRateMonitor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class HeartRateInputServiceTest {
    @Before
    fun setUp() {
        HeartRateManager.stop()
        val stoppedField = HeartRateMonitor::class.java.getDeclaredField("stopped").apply { isAccessible = true }
        (stoppedField.get(HeartRateManager) as AtomicBoolean).set(false)
        RideLifecycleSnapshotStore.resetForTest()
    }

    @After
    fun tearDown() {
        HeartRateManager.stop()
        RideLifecycleSnapshotStore.resetForTest()
    }

    @Test
    fun `parses 1-byte raw uint8 bpm`() {
        assertEquals(142, parseHeartRateInputPayload(byteArrayOf(142.toByte())))
        assertEquals(65, parseHeartRateInputPayload(byteArrayOf(65)))
    }

    @Test
    fun `parses Bluetooth SIG uint8 and uint16 heart rate measurement payloads`() {
        assertEquals(158, parseHeartRateInputPayload(byteArrayOf(0x00, 158.toByte())))
        // flags bit0 = 1 -> uint16 little-endian (185 = 0x00B9)
        assertEquals(185, parseHeartRateInputPayload(byteArrayOf(0x01, 0xB9.toByte(), 0x00)))
    }

    @Test
    fun `rejects empty, truncated, zero, and out-of-range payloads`() {
        assertNull(parseHeartRateInputPayload(null))
        assertNull(parseHeartRateInputPayload(byteArrayOf()))
        assertNull(parseHeartRateInputPayload(byteArrayOf(0)))
        assertNull(parseHeartRateInputPayload(byteArrayOf(0x00, 0)))
        assertNull(parseHeartRateInputPayload(byteArrayOf(0x00, 15)))
        assertNull(parseHeartRateInputPayload(byteArrayOf(0x01, 0x80.toByte()))) // truncated uint16
        assertNull(parseHeartRateInputPayload(byteArrayOf(0x01, 0xFF.toByte(), 0x01))) // 511 bpm
    }

    @Test
    fun `external heart rate updates HeartRateManager and clears on disconnect`() {
        HeartRateManager.onExternalHeartRate("AA:BB:CC:DD:EE:FF", "Jim's Watch", 146)
        assertEquals(146, HeartRateManager.heartRate.value)
        assertEquals("Jim's Watch", HeartRateManager.connectedDevice.value?.name)
        assertEquals("AA:BB:CC:DD:EE:FF", HeartRateManager.connectedDevice.value?.address)

        // Unrelated disconnect does not clear active Watch HR
        HeartRateManager.onExternalHeartRateDisconnected("11:22:33:44:55:66")
        assertEquals(146, HeartRateManager.heartRate.value)

        // Matching disconnect clears active Watch HR
        HeartRateManager.onExternalHeartRateDisconnected("AA:BB:CC:DD:EE:FF")
        assertNull(HeartRateManager.heartRate.value)
        assertNull(HeartRateManager.connectedDevice.value)
    }

    @Test
    fun `blank external device name falls back to BLE Heart Rate`() {
        HeartRateManager.onExternalHeartRate("AA:BB:CC:DD:EE:FF", null, 132)
        assertEquals("BLE Heart Rate", HeartRateManager.connectedDevice.value?.name)
    }

    @Test
    fun `encodes 8-byte little-endian ride lifecycle payload matching watch parser`() {
        // version=1, state=FINISHED(3), rideId=0x12345678, sequence=42 (0x002A)
        val payload = encodeRideLifecyclePayload(
            state = RideLifecycleState.FINISHED,
            rideId = 0x12345678,
            sequence = 42,
        )
        assertArrayEquals(
            byteArrayOf(0x01, 0x03, 0x78, 0x56, 0x34, 0x12, 0x2A, 0x00),
            payload,
        )
    }

    @Test
    fun `parses ride lifecycle state strings case-insensitively`() {
        assertEquals(RideLifecycleState.ACTIVE, RideLifecycleState.parse("active"))
        assertEquals(RideLifecycleState.PAUSED, RideLifecycleState.parse("PAUSED"))
        assertEquals(RideLifecycleState.FINISHED, RideLifecycleState.parse("FINISHED"))
        assertEquals(RideLifecycleState.DISCARDED, RideLifecycleState.parse("discarded"))
        assertNull(RideLifecycleState.parse("unknown"))
        assertNull(RideLifecycleState.parse(null))
    }

    @Test
    fun `snapshot store increments sequence monotonically`() {
        val first = RideLifecycleSnapshotStore.record(RideLifecycleState.ACTIVE, 100)
        val second = RideLifecycleSnapshotStore.record(RideLifecycleState.FINISHED, 100)
        assertEquals(1, (first[6].toInt() and 0xFF) or ((first[7].toInt() and 0xFF) shl 8))
        assertEquals(2, (second[6].toInt() and 0xFF) or ((second[7].toInt() and 0xFF) shl 8))
        assertArrayEquals(second, RideLifecycleSnapshotStore.currentPayload())
    }

    @Test
    fun `snapshot store invalidation resets to IDLE while advancing sequence`() {
        val active = RideLifecycleSnapshotStore.record(RideLifecycleState.ACTIVE, 42)
        assertEquals(RideLifecycleState.ACTIVE.code, active[1])

        val invalidated = RideLifecycleSnapshotStore.invalidate()
        assertEquals(RideLifecycleState.IDLE.code, invalidated[1])
        assertEquals(0, invalidated[2].toInt() or invalidated[3].toInt() or invalidated[4].toInt() or invalidated[5].toInt())
        val seq = (invalidated[6].toInt() and 0xFF) or ((invalidated[7].toInt() and 0xFF) shl 8)
        assertEquals(2, seq)
        assertArrayEquals(invalidated, RideLifecycleSnapshotStore.currentPayload())
    }

    @Test
    fun `ride lifecycle id extra defaults absent to zero and rejects wrong types`() {
        assertEquals(0, parseRideLifecycleIdExtra(present = false, rawValue = null))
        assertEquals(0, parseRideLifecycleIdExtra(present = true, rawValue = null))
        assertEquals(1234, parseRideLifecycleIdExtra(present = true, rawValue = 1234))
        assertNull(parseRideLifecycleIdExtra(present = true, rawValue = 1234L))
        assertNull(parseRideLifecycleIdExtra(present = true, rawValue = "1234"))
    }
}
