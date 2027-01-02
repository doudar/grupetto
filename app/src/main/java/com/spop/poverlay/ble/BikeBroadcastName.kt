package com.spop.poverlay.ble

/**
 * Validates, normalizes, and resolves the broadcast name Grupetto advertises over Bluetooth LE
 * (adapter name in the scan response) and DirCon (mDNS service instance name).
 *
 * Manufacturer data (`0xFFFF`, `"GRUP-<serial>"`) and GATT Device Information stay unchanged so
 * existing apps, multi-bike disambiguation, and SmartSpin2k matching continue working.
 */
object BikeBroadcastName {
    const val DefaultName = "Grupetto"

    /**
     * Maximum length in ASCII bytes/characters for a custom BLE/DirCon broadcast name.
     *
     * Legacy BLE scan responses are capped at 31 bytes total (Bluetooth Core Spec Vol 6, Part B,
     * §2.3.1.4). Grupetto's scan response carries `0xFFFF` `"GRUP-<serial>"` manufacturer data
     * (13 bytes for a 4-char serial) plus the 2-byte Complete Local Name AD header, leaving 16
     * bytes of raw headroom; capping at 11 ASCII bytes matches SmartSpin2k's conservative BLE
     * budget, preserves room for future scan-response fields, and avoids truncation on compact
     * watch screens.
     */
    const val MaxLength = 11

    const val LegacyScanResponseMaxBytes = 31
    const val AdFieldHeaderBytes = 2
    const val ManufacturerCompanyIdBytes = 2

    enum class ValidationError {
        Empty,
        InvalidCharacters,
        InvalidLeadingChar,
        TooLong,
    }

    /**
     * Computes the safe maximum ASCII byte length for the Complete Local Name given the byte size
     * of the manufacturer-specific payload placed in the same legacy 31-byte scan response,
     * clamped to [MaxLength].
     */
    fun maxBytesForScanResponse(manufacturerPayloadBytes: Int): Int {
        val manufacturerAdBytes =
            AdFieldHeaderBytes + ManufacturerCompanyIdBytes + manufacturerPayloadBytes.coerceAtLeast(0)
        val remaining = LegacyScanResponseMaxBytes - manufacturerAdBytes - AdFieldHeaderBytes
        return remaining.coerceIn(0, MaxLength)
    }

    /** Strict printable ASCII allowlist safe for BLE advertising, Android setName, and mDNS. */
    fun isAllowedChar(c: Char): Boolean =
        isAsciiAlphaNum(c) || c == ' ' || c == '-' || c == '_' || c == '+'

    fun isAsciiAlphaNum(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9'

    /**
     * Validates raw user input before saving. Rejects disallowed characters (non-ASCII, control
     * characters, `.` and `\` which require DNS-SD escaping), leading punctuation, blank names,
     * and names longer than [maxLength].
     */
    fun validateInput(raw: String, maxLength: Int = MaxLength): ValidationError? {
        if (raw.any { !isAllowedChar(it) }) return ValidationError.InvalidCharacters
        val collapsed = collapseAsciiSpaces(raw)
        if (collapsed.isEmpty()) return ValidationError.Empty
        if (!isAsciiAlphaNum(collapsed[0])) return ValidationError.InvalidLeadingChar
        if (collapsed.length > maxLength) return ValidationError.TooLong
        return null
    }

    /**
     * Strips disallowed characters, collapses consecutive ASCII spaces, trims leading/trailing
     * spaces, and truncates cleanly to [maxLength] ASCII bytes without leaving a trailing space.
     */
    fun normalize(raw: String, maxLength: Int = MaxLength): String {
        if (maxLength <= 0) return ""
        val filtered = buildString(raw.length) {
            for (c in raw) {
                if (isAllowedChar(c)) append(c)
            }
        }
        return collapseAsciiSpaces(filtered)
            .take(maxLength)
            .trimEnd { it == ' ' }
    }

    fun isValid(normalized: String, maxLength: Int = MaxLength): Boolean =
        normalized.isNotEmpty() &&
            normalized.length <= maxLength &&
            isAsciiAlphaNum(normalized[0]) &&
            normalized.all(::isAllowedChar)

    /**
     * Resolves the effective broadcast name. Always returns [DefaultName] (`"Grupetto"`) when
     * custom naming is disabled or when no valid custom name is stored.
     */
    fun resolve(enabled: Boolean, customName: String?, maxLength: Int = MaxLength): String {
        if (!enabled) return DefaultName
        val normalized = normalize(customName.orEmpty(), maxLength)
        return if (isValid(normalized, maxLength)) normalized else DefaultName
    }

    /** Length of [raw] after trimming outer ASCII spaces and collapsing internal space runs. */
    fun effectiveLength(raw: String): Int = collapseAsciiSpaces(raw).length

    private fun collapseAsciiSpaces(text: String): String {
        val result = StringBuilder(text.length)
        var pendingSpace = false
        for (c in text) {
            if (c == ' ') {
                if (result.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) {
                    result.append(' ')
                    pendingSpace = false
                }
                result.append(c)
            }
        }
        return result.toString()
    }
}
