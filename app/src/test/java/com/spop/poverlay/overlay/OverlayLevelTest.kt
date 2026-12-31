package com.spop.poverlay.overlay

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.LifecycleOwner
import com.spop.poverlay.BootStartMode
import com.spop.poverlay.ConfigurationRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayLevelTest {
    private val stored = mutableMapOf<String, Any>("serialNumber" to "1234")
    private val preferences = mockk<SharedPreferences>(relaxed = true)
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true)
    private val context = mockk<Context>()

    init {
        every { context.getSharedPreferences(ConfigurationRepository.SharedPrefsName, Context.MODE_PRIVATE) } returns preferences
        every { preferences.getString(any(), any()) } answers {
            stored[firstArg<String>()] as String? ?: secondArg<String?>()
        }
        every { preferences.getFloat(any(), any()) } answers {
            stored[firstArg<String>()] as Float? ?: secondArg<Float>()
        }
        every { preferences.getBoolean(any(), any()) } answers {
            stored[firstArg<String>()] as Boolean? ?: secondArg<Boolean>()
        }
        every { preferences.getInt(any(), any()) } answers {
            stored[firstArg<String>()] as Int? ?: secondArg<Int>()
        }
        every { preferences.edit() } returns editor
        every { editor.putString(any(), any()) } answers {
            stored[firstArg()] = secondArg<String>()
            editor
        }
        every { editor.putBoolean(any(), any()) } answers {
            stored[firstArg()] = secondArg<Boolean>()
            editor
        }
    }

    private fun repository(): ConfigurationRepository =
        ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true))

    @Test
    fun `defaults preserve Metrics overlay and Overlay boot mode on upgrade`() {
        repository().use { config ->
            assertEquals(OverlayLevel.Metrics, config.overlayLevel.value)
            assertEquals(OverlayLevel.Metrics, config.overlayLevelState.value.lastOpenLevel)
            assertEquals(BootStartMode.Overlay, config.bootStartMode.value)
        }
    }

    @Test
    fun `Grupetto-only rider toggles Icon and Metrics cleanly in one tap`() {
        var state = OverlayLevelState()
        state = state.onBadgeTap()
        assertEquals(OverlayLevel.Icon, state.level)
        assertEquals(OverlayLevel.Metrics, state.lastOpenLevel)

        state = state.onBadgeTap()
        assertEquals(OverlayLevel.Metrics, state.level)
        assertEquals(OverlayLevel.Metrics, state.lastOpenLevel)
    }

    @Test
    fun `dual-app rider toggles Icon and Status bar cleanly and can expand to Metrics`() {
        var state = OverlayLevelState().onCollapseToStatus()
        assertEquals(OverlayLevel.Status, state.level)
        assertEquals(OverlayLevel.Status, state.lastOpenLevel)

        state = state.onBadgeTap()
        assertEquals(OverlayLevel.Icon, state.level)
        assertEquals(OverlayLevel.Status, state.lastOpenLevel)

        state = state.onBadgeTap()
        assertEquals(OverlayLevel.Status, state.level)

        state = state.onExpandToMetrics()
        assertEquals(OverlayLevel.Metrics, state.level)
        assertEquals(OverlayLevel.Metrics, state.lastOpenLevel)
    }

    @Test
    fun `overlay level, last open level, and boot start mode persist across repository recreation`() {
        repository().use { config ->
            config.setBootStartMode(BootStartMode.Headless)
            config.onOverlayCollapseToStatus()
            config.onOverlayBadgeTap()
            assertEquals(OverlayLevel.Icon, config.overlayLevel.value)
        }

        repository().use { config ->
            assertEquals(BootStartMode.Headless, config.bootStartMode.value)
            assertEquals(OverlayLevel.Icon, config.overlayLevel.value)
            assertEquals(OverlayLevel.Status, config.overlayLevelState.value.lastOpenLevel)

            config.onOverlayBadgeTap()
            assertEquals(OverlayLevel.Status, config.overlayLevel.value)
        }
    }

    @Test
    fun `invalid stored values fall back safely`() {
        stored[ConfigurationRepository.Preferences.OverlayLevel.key] = "bogus"
        stored[ConfigurationRepository.Preferences.OverlayLastOpenLevel.key] = OverlayLevel.Icon.name
        stored[ConfigurationRepository.Preferences.BootStartMode.key] = "bogus"

        repository().use { config ->
            assertEquals(OverlayLevel.Metrics, config.overlayLevel.value)
            assertEquals(OverlayLevel.Metrics, config.overlayLevelState.value.lastOpenLevel)
            assertEquals(BootStartMode.Overlay, config.bootStartMode.value)
        }
    }

    @Test
    fun `dragging circular icon to a screen corner keeps bottom dock without flipping to side column`() {
        val level = MutableStateFlow(OverlayLevel.Icon)
        val dialog = OverlayDialogViewModel(
            screenSize = Size(1920f, 1080f),
            isMinimized = MutableStateFlow(false),
            initialHorizontalOffset = 0f,
            initialLocation = OverlayLocation.Bottom,
            savedSideOffset = null,
            allowSideDocking = { level.value != OverlayLevel.Icon },
        )
        dialog.onTimerOverlayLayout(IntSize(72, 72))
        dialog.onOverlayLayout(IntSize(72, 72), OverlayLocation.Bottom)

        // Drag all the way into the bottom-right corner and push past the edge.
        dialog.processHorizontalDrag(1200f)
        dialog.processHorizontalDrag(300f)
        dialog.processFingerAtEdge(1910f)

        assertEquals(OverlayLocation.Bottom, dialog.dialogLocation.value)
        // Clamped cleanly to (1920 - 72) / 2 = 924 px.
        assertEquals(924f, dialog.dialogOrigin.value.x, 0.5f)
    }
}
