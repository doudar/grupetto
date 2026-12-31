package com.spop.poverlay.ble

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.LifecycleOwner
import com.spop.poverlay.ConfigurationRepository
import com.spop.poverlay.util.shortMachineName
import io.mockk.every
import io.mockk.mockk
import org.afferfree.Machine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BikeBroadcastNameTest {

    @Test
    fun `legacy mode always returns Grupetto`() {
        assertEquals("Grupetto", BikeBroadcastName.format(BikeNameMode.Legacy, "Bike+", "1909"))
        assertEquals("Grupetto", BikeBroadcastName.format(BikeNameMode.Legacy, "Tread+", "ABCD"))
        assertEquals("Grupetto", BikeBroadcastName.format(BikeNameMode.Legacy, "Grup", ""))
    }

    @Test
    fun `shortMachineName and format produce 11-byte-or-less names for every Peloton model`() {
        data class Case(
            val onPeloton: Boolean,
            val model: String,
            val platform: String?,
            val controller: Machine? = null,
            val expected: String,
        )
        val cases = listOf(
            Case(true, "PLTN-TTR01", "titan", expected = "Bike+ 1909"),
            Case(true, "PLTN-RB1VQ", "v1", expected = "Bike 1909"),
            Case(true, "PLTN-RB1VQ", null, expected = "Bike 1909"),
            Case(true, "PLTN-G700", "v1", expected = "Bike 1909"),
            Case(true, "PLTN-G700", null, expected = "Cross 1909"),
            Case(true, "PLTN-TTR01", "prism", expected = "Tread 1909"),
            Case(true, "PLTN-TTR01", "aurora", expected = "Tread+ 1909"),
            Case(true, "PLTN-TTR01", "caesar", expected = "Row 1909"),
            Case(true, "PLTN-TTR01", "flatiron", expected = "Bike+ 1909"),
            Case(true, "PLTN-TTR01", "phoenix", expected = "Grup 1909"),
            Case(true, "PLTN-TTR01", null, expected = "Grup 1909"),
            Case(false, "Pixel 8", null, expected = "Grup 1909"),
        )
        for (c in cases) {
            val prefix = shortMachineName(c.onPeloton, c.model, c.platform, c.controller)
            val formatted = BikeBroadcastName.format(BikeNameMode.ModelSerial, prefix, "1909")
            assertEquals("case=$c", c.expected, formatted)
            assertTrue(
                "Expected <= ${BikeBroadcastName.MaxUtf8Bytes} bytes for '$formatted'",
                formatted.toByteArray(Charsets.UTF_8).size <= BikeBroadcastName.MaxUtf8Bytes,
            )
        }
    }

    @Test
    fun `long prefix is trimmed to preserve full 4-char serial within 11 UTF-8 bytes`() {
        val formatted = BikeBroadcastName.format(BikeNameMode.ModelSerial, "VeryLongModelName", "9F0E")
        assertEquals("VeryLo 9F0E", formatted)
        assertEquals(11, formatted.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun `serial sanitization normalizes case, strips punctuation, and preserves last 4 chars`() {
        assertEquals("Bike+ 19AB", BikeBroadcastName.format(BikeNameMode.ModelSerial, "Bike+", " 19-ab "))
        assertEquals("Bike+ 9F0E", BikeBroadcastName.format(BikeNameMode.ModelSerial, "Bike+", "GRUP-9f0e"))
        assertEquals("Bike+ 7A", BikeBroadcastName.format(BikeNameMode.ModelSerial, "Bike+", "7a"))
        assertEquals("Bike+", BikeBroadcastName.format(BikeNameMode.ModelSerial, "Bike+", "  --- "))
    }

    @Test
    fun `bike name mode defaults to Legacy and persists across repository recreation`() {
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

        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true)).use { config ->
            assertEquals(BikeNameMode.Legacy, config.bikeNameMode.value)
            config.setBikeNameMode(BikeNameMode.ModelSerial)
            assertEquals(BikeNameMode.ModelSerial, config.bikeNameMode.value)
        }

        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true)).use { config ->
            assertEquals(BikeNameMode.ModelSerial, config.bikeNameMode.value)
        }

        stored[ConfigurationRepository.Preferences.BikeNameMode.key] = "invalid-mode"
        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true)).use { config ->
            assertEquals(BikeNameMode.Legacy, config.bikeNameMode.value)
        }
    }
}
