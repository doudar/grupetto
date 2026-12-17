package com.spop.poverlay.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import com.spop.poverlay.sensor.heartrate.HeartRateManager
import java.util.UUID

object HeartRateInputConstants {
    /** Custom primary GATT service for inbound BLE heart-rate writes (e.g., standalone Apple Watch). */
    val ServiceUUID: UUID = UUID.fromString("7a4c0001-8c3d-4e5b-9f12-3a6b7c8d9e0f")

    /**
     * Writable characteristic accepting either a 1-byte raw uint8 BPM `[bpm]`
     * or a standard Bluetooth SIG Heart Rate Measurement payload (`[flags, bpm]` / `[flags, lo, hi]`).
     */
    val HeartRateWriteUUID: UUID = UUID.fromString("7a4c0002-8c3d-4e5b-9f12-3a6b7c8d9e0f")

    const val MIN_VALID_BPM = 25
    const val MAX_VALID_BPM = 250
}

internal fun parseHeartRateInputPayload(value: ByteArray?): Int? {
    if (value == null || value.isEmpty()) return null
    val bpm = when {
        value.size == 1 -> value[0].toInt() and 0xFF
        else -> {
            val flags = value[0].toInt() and 0xFF
            val isUint16 = (flags and 0x01) != 0
            if (isUint16) {
                if (value.size < 3) return null
                (value[1].toInt() and 0xFF) or ((value[2].toInt() and 0xFF) shl 8)
            } else {
                value[1].toInt() and 0xFF
            }
        }
    }
    return bpm.takeIf { it in HeartRateInputConstants.MIN_VALID_BPM..HeartRateInputConstants.MAX_VALID_BPM }
}

/**
 * Inbound BLE heart-rate receiver for devices (such as a standalone Apple Watch running
 * CBCentralManager) that cannot act as a standard BLE Heart Rate Peripheral.
 *
 * Registered in the GATT database without adding its 128-bit UUID to the 31-byte primary
 * advertising packet: clients discover Grupetto via standard FTMS (0x1826) / Cycling Power (0x1818),
 * connect, and write live BPM here while simultaneously reading watts/cadence/speed.
 */
@Suppress("DEPRECATION")
class HeartRateInputService(server: BleServer) : BaseBleService(server) {
    private val heartRateWriteCharacteristic = BluetoothGattCharacteristic(
        HeartRateInputConstants.HeartRateWriteUUID,
        BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        BluetoothGattCharacteristic.PERMISSION_WRITE
    )

    override val service = BluetoothGattService(
        HeartRateInputConstants.ServiceUUID,
        BluetoothGattService.SERVICE_TYPE_PRIMARY
    ).apply {
        addCharacteristic(heartRateWriteCharacteristic)
    }

    override fun onSensorDataUpdated(
        cadence: Float,
        power: Float,
        speed: Float,
        resistance: Float,
        incline: Float
    ) = Unit

    override fun onCharacteristicWriteRequest(
        device: BluetoothDevice,
        requestId: Int,
        characteristic: BluetoothGattCharacteristic,
        preparedWrite: Boolean,
        responseNeeded: Boolean,
        offset: Int,
        value: ByteArray?
    ) {
        if (characteristic.uuid != HeartRateInputConstants.HeartRateWriteUUID) {
            super.onCharacteristicWriteRequest(
                device, requestId, characteristic, preparedWrite, responseNeeded, offset, value
            )
            return
        }
        if (preparedWrite || offset != 0) {
            if (responseNeeded) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null)
            }
            return
        }
        val bpm = parseHeartRateInputPayload(value)
        if (bpm == null) {
            if (responseNeeded) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH, offset, null)
            }
            return
        }
        val deviceName = try {
            device.name
        } catch (_: SecurityException) {
            null
        }
        HeartRateManager.onExternalHeartRate(device.address, deviceName, bpm)
        if (responseNeeded) {
            server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
        }
    }

    override fun onDisconnected(device: BluetoothDevice) {
        HeartRateManager.onExternalHeartRateDisconnected(device.address)
        super.onDisconnected(device)
    }
}
