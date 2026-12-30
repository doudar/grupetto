package com.spop.poverlay.ble

/**
 * Binary encoding for read-only characteristic `7A4C0004` (Bike Identity & Capabilities).
 *
 * Layout (little-endian):
 * - byte 0: protocolVersion (`0x02`)
 * - byte 1: featureBits (bitmask of [BikeIdentityCapabilities])
 * - bytes 2..5: hubEpoch (u32 LE, incremented on every bridge start so watches distinguish
 *   a restart/app-handoff from stale lifecycle sequence numbers)
 * - bytes 6..7: bikeIdLength (u16 LE, UTF-8 byte count, capped at [MAX_BIKE_ID_BYTES])
 * - bytes 8..: bikeId UTF-8 bytes (hardware-derived stable bike identity, never app name)
 */
object BikeIdentityCapabilities {
    const val PROTOCOL_VERSION: Byte = 0x02
    const val MAX_BIKE_ID_BYTES = 64

    /**
     * Maximum UTF-8 byte length for the BLE Complete Local Name AD structure so that the 31-byte
     * scan response always fits alongside the 13-byte `0xFFFF` `"GRUP-XXXX"` manufacturer payload
     * (`31 - 13 - 2 = 16`).
     */
    const val MAX_BLE_ADVERTISED_NAME_BYTES = 16

    const val DEFAULT_GENERIC_BLE_NAME = "Peloton Bridge"

    const val FEATURE_FTMS: Int = 1 shl 0
    const val FEATURE_CPS: Int = 1 shl 1
    const val FEATURE_WATCH_HR_IN: Int = 1 shl 2
    const val FEATURE_RIDE_LIFECYCLE: Int = 1 shl 3
    const val FEATURE_BIKE_CONTROL: Int = 1 shl 4
    const val FEATURE_ARBITER: Int = 1 shl 5
}

/**
 * Normalizes a hardware [modelNumber] (from `machineModelNumber`) into a standardized,
 * app-agnostic BLE/DirCon bike name that is guaranteed to fit within the 16-byte BLE scan-response
 * budget (`<= 16` UTF-8 bytes) alongside `GRUP-<serial>` manufacturer data.
 */
fun standardBikeBleName(modelNumber: String): String {
    val trimmed = modelNumber.trim()
    val candidate = when {
        trimmed.isEmpty() || trimmed.equals(com.spop.poverlay.util.GenericModelNumber, ignoreCase = true) ->
            BikeIdentityCapabilities.DEFAULT_GENERIC_BLE_NAME
        trimmed.equals("Peloton Cross Trainer", ignoreCase = true) -> "Peloton G700"
        else -> trimmed
    }
    return clampUtf8Bytes(candidate, BikeIdentityCapabilities.MAX_BLE_ADVERTISED_NAME_BYTES)
}

/**
 * Deterministically maps a cross-app hardware identifier (such as a Peloton frame serial) to the
 * 4-hex-digit serial format used in `GRUP-<serial>`, Device Information `0x2A25`, and `7A4C0004`,
 * so multiple apps signed with different keys produce the exact same identity on the same bike.
 */
fun stableHardwareSerial(hardwareId: String?): String? {
    val normalized = hardwareId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    return com.spop.poverlay.util.DeviceSerial.fromAndroidId(normalized)
}

internal fun clampUtf8Bytes(text: String, maxBytes: Int): String {
    val trimmed = text.trim()
    val bytes = trimmed.toByteArray(Charsets.UTF_8)
    if (bytes.size <= maxBytes) return trimmed
    var end = maxBytes
    // Step back across any trailing UTF-8 continuation bytes (10xxxxxx) so multi-byte characters
    // and surrogate pairs are never split mid-sequence.
    while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
        end--
    }
    return String(bytes, 0, end, Charsets.UTF_8).trimEnd()
}

data class BikeIdentityPayload(
    val protocolVersion: Int,
    val featureBits: Int,
    val hubEpoch: Int,
    val bikeId: String,
)

fun encodeBikeIdentityPayload(
    featureBits: Int,
    hubEpoch: Int,
    bikeId: String,
    protocolVersion: Byte = BikeIdentityCapabilities.PROTOCOL_VERSION,
): ByteArray {
    val idBytes = clampUtf8Bytes(bikeId, BikeIdentityCapabilities.MAX_BIKE_ID_BYTES)
        .toByteArray(Charsets.UTF_8)
    val len = idBytes.size
    val out = ByteArray(8 + len)
    out[0] = protocolVersion
    out[1] = (featureBits and 0xFF).toByte()
    out[2] = (hubEpoch and 0xFF).toByte()
    out[3] = ((hubEpoch ushr 8) and 0xFF).toByte()
    out[4] = ((hubEpoch ushr 16) and 0xFF).toByte()
    out[5] = ((hubEpoch ushr 24) and 0xFF).toByte()
    out[6] = (len and 0xFF).toByte()
    out[7] = ((len ushr 8) and 0xFF).toByte()
    idBytes.copyInto(out, destinationOffset = 8)
    return out
}

fun decodeBikeIdentityPayload(bytes: ByteArray?): BikeIdentityPayload? {
    if (bytes == null || bytes.size < 8) return null
    val version = bytes[0].toInt() and 0xFF
    val features = bytes[1].toInt() and 0xFF
    val epoch = (bytes[2].toInt() and 0xFF) or
        ((bytes[3].toInt() and 0xFF) shl 8) or
        ((bytes[4].toInt() and 0xFF) shl 16) or
        ((bytes[5].toInt() and 0xFF) shl 24)
    val len = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
    if (bytes.size < 8 + len) return null
    val bikeId = String(bytes, 8, len, Charsets.UTF_8)
    return BikeIdentityPayload(version, features, epoch, bikeId)
}
