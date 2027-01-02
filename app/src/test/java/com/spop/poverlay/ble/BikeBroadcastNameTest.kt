package com.spop.poverlay.ble

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.LifecycleOwner
import com.spop.poverlay.ConfigurationRepository
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BikeBroadcastNameTest {

    @Test
    fun `disabled mode always resolves to Grupetto regardless of stored custom name`() {
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = false, customName = "Bike+ 1909"))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = false, customName = "Studio 2"))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = false, customName = ""))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = false, customName = null))
    }

    @Test
    fun `enabled mode with empty or invalid custom name falls back safely to Grupetto`() {
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = true, customName = ""))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = true, customName = "   "))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = true, customName = null))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = true, customName = "---"))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = true, customName = "_Bike"))
        assertEquals("Grupetto", BikeBroadcastName.resolve(enabled = true, customName = "🚴‍♂️🔥"))
    }

    @Test
    fun `validateInput accepts BLE-safe ASCII names up to 11 characters`() {
        val valid = listOf(
            "Bike+ 1909",
            "Tread+ 1909",
            "Jim_Bike-1",
            "A",
            "12345678901",
            "  Bike  1  ",
            "Grupetto",
            "grupetto",
        )
        for (candidate in valid) {
            assertNull("Expected valid for '$candidate'", BikeBroadcastName.validateInput(candidate))
        }
    }

    @Test
    fun `validateInput rejects disallowed characters, leading symbols, blanks, and over-length names`() {
        assertEquals(BikeBroadcastName.ValidationError.Empty, BikeBroadcastName.validateInput(""))
        assertEquals(BikeBroadcastName.ValidationError.Empty, BikeBroadcastName.validateInput("   "))

        // Leading punctuation (including '_' which can confuse naive DNS-SD parsers)
        assertEquals(BikeBroadcastName.ValidationError.InvalidLeadingChar, BikeBroadcastName.validateInput("-Bike"))
        assertEquals(BikeBroadcastName.ValidationError.InvalidLeadingChar, BikeBroadcastName.validateInput("+Bike"))
        assertEquals(BikeBroadcastName.ValidationError.InvalidLeadingChar, BikeBroadcastName.validateInput("_Bike"))
        assertEquals(BikeBroadcastName.ValidationError.InvalidLeadingChar, BikeBroadcastName.validateInput("  -Bike"))

        // Disallowed chars: non-ASCII, emoji, control chars, DNS-SD escaping chars ('.', '\\'), punctuation
        val badChars = listOf(
            "Bike.1",
            "Bike\\1",
            "Jim's Bike",
            "Bike!1",
            "Café Bike",
            "Bike 🚴",
            "Bike\n1",
            "Bike\t1",
            "Bike\u00001",
            "Ｂｉｋｅ",
        )
        for (candidate in badChars) {
            assertEquals(
                "Expected InvalidCharacters for '$candidate'",
                BikeBroadcastName.ValidationError.InvalidCharacters,
                BikeBroadcastName.validateInput(candidate),
            )
        }

        // Over 11 characters
        assertEquals(BikeBroadcastName.ValidationError.TooLong, BikeBroadcastName.validateInput("Peloton Bike"))
        assertEquals(BikeBroadcastName.ValidationError.TooLong, BikeBroadcastName.validateInput("123456789012"))
    }

    @Test
    fun `normalize collapses spaces, strips disallowed chars, and avoids trailing space after truncation`() {
        assertEquals("Bike+ 1909", BikeBroadcastName.normalize("  Bike+   1909  "))
        assertEquals("Bike 1", BikeBroadcastName.normalize("Bike. 🚴 1"))
        // Truncating "1234567890 123" to 11 chars would end on a space unless trimmed again.
        assertEquals("1234567890", BikeBroadcastName.normalize("1234567890 123"))
        assertEquals("12345678901", BikeBroadcastName.normalize("123456789012345"))
        assertTrue(BikeBroadcastName.isValid("Bike+ 1909"))
        assertFalse(BikeBroadcastName.isValid("_Bike"))
        assertFalse(BikeBroadcastName.isValid("123456789012"))
    }

    @Test
    fun `scan response byte budget always fits inside 31-byte legacy BLE limit`() {
        val standardManufacturerPayload = "GRUP-1909".toByteArray(Charsets.UTF_8)
        val maxNameBytes = BikeBroadcastName.maxBytesForScanResponse(standardManufacturerPayload.size)
        assertEquals(BikeBroadcastName.MaxLength, maxNameBytes)

        val maxLengthName = "Tread+ 1909"
        assertEquals(11, maxLengthName.toByteArray(Charsets.UTF_8).size)
        val totalScanResponseBytes =
            BikeBroadcastName.AdFieldHeaderBytes +
                BikeBroadcastName.ManufacturerCompanyIdBytes +
                standardManufacturerPayload.size +
                BikeBroadcastName.AdFieldHeaderBytes +
                maxLengthName.toByteArray(Charsets.UTF_8).size
        assertTrue(
            "Expected scan response <= 31 bytes, got $totalScanResponseBytes",
            totalScanResponseBytes <= BikeBroadcastName.LegacyScanResponseMaxBytes,
        )

        // Defensively shrinks below 11 if a non-standard serial ever consumes more scan-response space.
        assertEquals(8, BikeBroadcastName.maxBytesForScanResponse(17))
        assertEquals(0, BikeBroadcastName.maxBytesForScanResponse(30))
    }

    @Test
    fun `custom broadcast name toggle and value persist across repository recreation and sanitize corrupted prefs`() {
        val stored = mutableMapOf<String, Any>("serialNumber" to "1909")
        val prefs = mockk<SharedPreferences>(relaxed = true)
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        val context = mockk<Context>()
        every { context.getSharedPreferences(ConfigurationRepository.SharedPrefsName, Context.MODE_PRIVATE) } returns prefs
        every { prefs.getString(any(), any()) } answers {
            stored[firstArg<String>()] as String? ?: secondArg<String?>()
        }
        every { prefs.getBoolean(any(), any()) } answers {
            stored[firstArg<String>()] as Boolean? ?: secondArg<Boolean>()
        }
        every { prefs.getInt(any(), any()) } answers {
            stored[firstArg<String>()] as Int? ?: secondArg<Int>()
        }
        every { prefs.getFloat(any(), any()) } answers {
            stored[firstArg<String>()] as Float? ?: secondArg<Float>()
        }
        every { prefs.edit() } returns editor
        every { editor.putString(any(), any()) } answers {
            stored[firstArg()] = secondArg<String>()
            editor
        }
        every { editor.putBoolean(any(), any()) } answers {
            stored[firstArg()] = secondArg<Boolean>()
            editor
        }

        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true)).use { config ->
            assertFalse(config.customBroadcastNameEnabled.value)
            assertEquals("", config.customBroadcastName.value)
            config.setCustomBroadcastNameEnabled(true)
            config.setCustomBroadcastName("  Bike+  1  ")
            assertTrue(config.customBroadcastNameEnabled.value)
            assertEquals("Bike+ 1", config.customBroadcastName.value)
        }

        // Turning off preserves the saved custom name so re-enabling restores it.
        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true)).use { config ->
            assertTrue(config.customBroadcastNameEnabled.value)
            assertEquals("Bike+ 1", config.customBroadcastName.value)
            config.setCustomBroadcastNameEnabled(false)
            assertFalse(config.customBroadcastNameEnabled.value)
            assertEquals("Bike+ 1", config.customBroadcastName.value)
        }

        // Corrupted prefs value (non-ASCII / over-length) is sanitized on load.
        stored[ConfigurationRepository.Preferences.CustomBroadcastName.key] = "Bike🚴 123456789"
        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true)).use { config ->
            assertEquals("Bike 123456", config.customBroadcastName.value)
        }

        // Completely invalid prefs value clears cleanly so effective name falls back to Grupetto.
        stored[ConfigurationRepository.Preferences.CustomBroadcastName.key] = "_bad"
        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true)).use { config ->
            assertEquals("", config.customBroadcastName.value)
        }
    }
}
