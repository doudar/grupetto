package com.spop.poverlay.ble

/**
 * Selects the broadcast name Grupetto advertises over Bluetooth LE (adapter name in the scan
 * response) and DirCon (mDNS service instance name).
 *
 * Manufacturer data (`0xFFFF`, `"GRUP-<serial>"`) and GATT Device Information stay unchanged in
 * both modes so existing apps and SmartSpin2k matching continue working.
 */
enum class BikeNameMode {
    /** Existing default: advertises as `"Grupetto"`. */
    Legacy,
    /** Short Peloton model + 4-char serial capped at 11 UTF-8 bytes (e.g. `"Bike+ 1909"`). */
    ModelSerial;

    companion object {
        fun fromName(name: String?): BikeNameMode =
            entries.firstOrNull { it.name == name } ?: Legacy
    }
}

object BikeBroadcastName {
    const val LegacyName = "Grupetto"
    const val FallbackPrefix = "Grup"

    /**
     * Hard UTF-8 byte cap for the BLE scan-response Complete Local Name.
     *
     * Legacy BLE scan responses carry 31 bytes total; alongside the 13-byte `0xFFFF` `"GRUP-<sn>"`
     * manufacturer-data AD structure (leaving 16 bytes for the name), 11 bytes provides a clean
     * margin across BLE stacks and avoids ellipsis truncation on compact watch displays while
     * keeping the 4-character ID visible in multi-Peloton households.
     */
    const val MaxUtf8Bytes = 11
    private const val SerialSuffixLength = 4

    /**
     * Resolves the broadcast name for [mode] from [shortModelPrefix] (produced by
     * [com.spop.poverlay.util.shortMachineName]) and the 4-character [serialNumber].
     *
     * Guarantees the returned string is strictly `<= [MaxUtf8Bytes]` UTF-8 bytes while keeping
     * the full 4-character unique ID visible for multi-equipment households.
     */
    fun format(
        mode: BikeNameMode,
        shortModelPrefix: String,
        serialNumber: String,
    ): String {
        if (mode == BikeNameMode.Legacy) return LegacyName

        val prefix = shortModelPrefix.trim().ifEmpty { FallbackPrefix }
        val serial = sanitizeSerial(serialNumber)
        if (serial.isEmpty()) {
            return trimToUtf8Bytes(prefix, MaxUtf8Bytes)
        }

        val suffix = " $serial"
        val maxPrefixBytes = (MaxUtf8Bytes - suffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
        val safePrefix = trimToUtf8Bytes(prefix, maxPrefixBytes)
        return "$safePrefix$suffix"
    }

    private fun sanitizeSerial(serialNumber: String): String {
        val cleaned = buildString(serialNumber.length) {
            for (ch in serialNumber.trim().uppercase()) {
                if (ch in '0'..'9' || ch in 'A'..'Z') append(ch)
            }
        }
        return if (cleaned.length > SerialSuffixLength) {
            cleaned.takeLast(SerialSuffixLength)
        } else {
            cleaned
        }
    }

    private fun trimToUtf8Bytes(text: String, maxBytes: Int): String {
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val result = StringBuilder()
        var used = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val piece = text.substring(i, i + charCount)
            val size = piece.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            result.append(piece)
            used += size
            i += charCount
        }
        return result.toString()
    }
}
