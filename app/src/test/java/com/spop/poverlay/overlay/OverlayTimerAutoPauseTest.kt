package com.spop.poverlay.overlay

import android.content.Context
import android.content.SharedPreferences
import android.text.format.DateUtils
import androidx.lifecycle.LifecycleOwner
import com.spop.poverlay.ConfigurationRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OverlayTimerAutoPauseTest {
    private val stored = mutableMapOf<String, Any>("serialNumber" to "1234")
    private val preferences = mockk<SharedPreferences>(relaxed = true)
    private val editor = mockk<SharedPreferences.Editor>(relaxed = true)
    private val context = mockk<Context>()

    @Before
    fun setUp() {
        mockkStatic(DateUtils::class)
        every { DateUtils.formatElapsedTime(any()) } answers { firstArg<Long>().toString() }
        every {
            context.getSharedPreferences(ConfigurationRepository.SharedPrefsName, Context.MODE_PRIVATE)
        } returns preferences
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
        every { editor.putBoolean(any(), any()) } answers {
            stored[firstArg()] = secondArg<Boolean>()
            editor
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(DateUtils::class)
    }

    private fun repository() = ConfigurationRepository(context, mockk<LifecycleOwner>(relaxed = true))

    @Test
    fun `auto-pause timer defaults to on and persists when disabled`() {
        repository().use { config ->
            assertTrue(config.autoPauseTimer.value)
            config.setAutoPauseTimer(false)
            assertFalse(config.autoPauseTimer.value)
        }
        repository().use { config ->
            assertFalse(config.autoPauseTimer.value)
        }
    }

    @Test
    fun `when auto-pause is on, stopping pedaling pauses the timer`() {
        val job = SupervisorJob()
        repository().use { config ->
            val timer = OverlayTimerViewModel(config, emptyFlow(), job + Dispatchers.Unconfined)
            val moving = MutableStateFlow(false)
            val reset = MutableStateFlow(0L)
            timer.observeMovement(moving, reset)

            assertTrue(timer.timerPaused.value)
            moving.value = true
            assertFalse(timer.timerPaused.value)
            moving.value = false
            assertTrue(timer.timerPaused.value)
            moving.value = true
            assertFalse(timer.timerPaused.value)
        }
        job.cancel()
    }

    @Test
    fun `when auto-pause is off, timer keeps running after pedaling stops`() {
        val job = SupervisorJob()
        repository().use { config ->
            config.setAutoPauseTimer(false)
            val timer = OverlayTimerViewModel(config, emptyFlow(), job + Dispatchers.Unconfined)
            val moving = MutableStateFlow(false)
            val reset = MutableStateFlow(0L)
            timer.observeMovement(moving, reset)

            // Does not start before initial movement
            assertTrue(timer.timerPaused.value)

            // Starts on movement and stays running when movement stops
            moving.value = true
            assertFalse(timer.timerPaused.value)
            moving.value = false
            assertFalse(timer.timerPaused.value)

            // Manual tap still pauses and resumes
            timer.onTimerTap()
            assertTrue(timer.timerPaused.value)
            timer.onTimerTap()
            assertFalse(timer.timerPaused.value)

            // Long press still resets
            timer.onTimerLongPress()
            assertTrue(timer.timerPaused.value)
        }
        job.cancel()
    }

    @Test
    fun `session reset still resets the timer when auto-pause is off`() {
        val job = SupervisorJob()
        repository().use { config ->
            config.setAutoPauseTimer(false)
            val timer = OverlayTimerViewModel(config, emptyFlow(), job + Dispatchers.Unconfined)
            val moving = MutableStateFlow(false)
            val reset = MutableStateFlow(0L)
            timer.observeMovement(moving, reset)

            moving.value = true
            moving.value = false
            assertFalse(timer.timerPaused.value)

            reset.value = 1L
            assertTrue(timer.timerPaused.value)
        }
        job.cancel()
    }

    @Test
    fun `toggling auto-pause off mid-ride takes effect immediately on next stop`() {
        val job = SupervisorJob()
        repository().use { config ->
            val timer = OverlayTimerViewModel(config, emptyFlow(), job + Dispatchers.Unconfined)
            val moving = MutableStateFlow(false)
            val reset = MutableStateFlow(0L)
            timer.observeMovement(moving, reset)

            moving.value = true
            moving.value = false
            assertTrue(timer.timerPaused.value)

            config.setAutoPauseTimer(false)
            moving.value = true
            moving.value = false
            assertFalse(timer.timerPaused.value)
        }
        job.cancel()
    }

    @Test
    fun `re-enabling auto-pause while stationary pauses the running timer immediately`() {
        val job = SupervisorJob()
        repository().use { config ->
            config.setAutoPauseTimer(false)
            val timer = OverlayTimerViewModel(config, emptyFlow(), job + Dispatchers.Unconfined)
            val moving = MutableStateFlow(false)
            val reset = MutableStateFlow(0L)
            timer.observeMovement(moving, reset)

            moving.value = true
            moving.value = false
            assertFalse(timer.timerPaused.value)

            config.setAutoPauseTimer(true)
            assertTrue(timer.timerPaused.value)
        }
        job.cancel()
    }

    @Test
    fun `toggling auto-pause while pedaling does not unpause a manually paused timer`() {
        val job = SupervisorJob()
        repository().use { config ->
            config.setAutoPauseTimer(false)
            val timer = OverlayTimerViewModel(config, emptyFlow(), job + Dispatchers.Unconfined)
            val moving = MutableStateFlow(false)
            val reset = MutableStateFlow(0L)
            timer.observeMovement(moving, reset)

            moving.value = true
            assertFalse(timer.timerPaused.value)

            timer.onTimerTap()
            assertTrue(timer.timerPaused.value)

            config.setAutoPauseTimer(true)
            assertTrue(timer.timerPaused.value)
        }
        job.cancel()
    }
}
