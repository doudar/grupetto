package com.spop.poverlay.ble

import com.spop.poverlay.sensor.heartrate.HeartRateManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class HeartRateInputServiceTest {
    @Before
    fun setUp() {
        HeartRateManager.stop()
        val stoppedField = HeartRateManager::class.java.getDeclaredField("stopped").apply { isAccessible = true }
        (stoppedField.get(HeartRateManager) as AtomicBoolean).set(false)
    }

    @After
    fun tearDown() {
        HeartRateManager.stop()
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
}
