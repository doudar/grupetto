package com.spop.poverlay

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import io.mockk.*
import org.junit.Before
import org.junit.Test

class BootReceiverTest {
    private val context = mockk<Context>()
    private val prefs = mockk<SharedPreferences>()
    private val intent = mockk<Intent>()
    private val permission = mockk<(Context) -> Boolean>()
    private val startOverlay = mockk<(Context) -> Unit>(relaxed = true)
    private val startHeadless = mockk<(Context) -> Unit>(relaxed = true)
    private val receiver = BootReceiver(permission, startOverlay, startHeadless)

    @Before fun setup() {
        every { context.applicationContext } returns context
        every { context.getSharedPreferences(ConfigurationRepository.SharedPrefsName, Context.MODE_PRIVATE) } returns prefs
        every { prefs.getBoolean(ConfigurationRepository.Preferences.AutoStartOnBoot.key, false) } returns true
        every { prefs.getString(ConfigurationRepository.Preferences.BootStartMode.key, null) } returns null
        every { intent.action } returns Intent.ACTION_BOOT_COMPLETED
        every { permission(context) } returns true
    }

    @Test fun `diagnostics never auto-start a saved broadcast or overlay`() {
        val app = mockk<GrupettoApplication>()
        every { context.applicationContext } returns app
        every { app.sensorInterface } returns mockk {
            every { diagnosticsOnly } returns true
        }
        receiver.onReceive(context, intent)
        verify(exactly = 0) { permission(any()) }
        verify(exactly = 0) { startOverlay(any()) }
        verify(exactly = 0) { startHeadless(any()) }
    }

    @Test fun `boot starts overlay when opted in and permitted`() {
        receiver.onReceive(context, intent)
        verify(exactly = 1) { startOverlay(context) }
        verify(exactly = 0) { startHeadless(any()) }
    }

    @Test fun `boot starts headless sensor bridge without requiring overlay permission`() {
        every { prefs.getString(ConfigurationRepository.Preferences.BootStartMode.key, null) } returns BootStartMode.Headless.name
        every { permission(context) } returns false
        receiver.onReceive(context, intent)
        verify(exactly = 1) { startHeadless(context) }
        verify(exactly = 0) { permission(any()) }
        verify(exactly = 0) { startOverlay(any()) }
    }

    @Test fun `other broadcasts do not start or read preferences`() {
        every { intent.action } returns Intent.ACTION_SCREEN_ON
        receiver.onReceive(context, intent)
        verify { context wasNot Called; startOverlay wasNot Called; startHeadless wasNot Called }
    }

    @Test fun `default opt out prevents startup`() {
        every { prefs.getBoolean(ConfigurationRepository.Preferences.AutoStartOnBoot.key, false) } returns false
        receiver.onReceive(context, intent)
        verify { startOverlay wasNot Called; startHeadless wasNot Called; permission wasNot Called }
    }

    @Test fun `missing overlay permission prevents overlay startup`() {
        every { permission(context) } returns false
        receiver.onReceive(context, intent)
        verify { startOverlay wasNot Called; startHeadless wasNot Called }
    }

    @Test fun `platform startup restrictions do not crash receiver in overlay or headless mode`() {
        for (error in listOf(IllegalStateException("background restriction"), SecurityException("permission revoked"))) {
            every { startOverlay(context) } throws error
            receiver.onReceive(context, intent)
        }
        verify(exactly = 2) { startOverlay(context) }

        every { prefs.getString(ConfigurationRepository.Preferences.BootStartMode.key, null) } returns BootStartMode.Headless.name
        for (error in listOf(IllegalStateException("background restriction"), SecurityException("permission revoked"))) {
            every { startHeadless(context) } throws error
            receiver.onReceive(context, intent)
        }
        verify(exactly = 2) { startHeadless(context) }
    }
}
