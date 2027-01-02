package com.spop.poverlay.dircon

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class DirConMdnsAdvertiserTest {

    private lateinit var context: Context
    private lateinit var appContext: Context
    private lateinit var nsdManager: NsdManager
    private val registeredNames = mutableListOf<String>()
    private val registeredListeners = mutableListOf<NsdManager.RegistrationListener>()

    @Before
    fun setUp() {
        context = mockk(relaxed = true)
        appContext = mockk(relaxed = true)
        nsdManager = mockk(relaxed = true)
        every { context.applicationContext } returns appContext
        every { appContext.getSystemService(Context.NSD_SERVICE) } returns nsdManager

        mockkConstructor(NsdServiceInfo::class)
        val infoNames = mutableMapOf<NsdServiceInfo, String>()
        every { anyConstructed<NsdServiceInfo>().serviceName = any() } answers {
            infoNames[self as NsdServiceInfo] = firstArg()
        }
        every { anyConstructed<NsdServiceInfo>().serviceName } answers {
            infoNames[self as NsdServiceInfo] ?: ""
        }
        every { anyConstructed<NsdServiceInfo>().serviceType = any() } returns Unit
        every { anyConstructed<NsdServiceInfo>().port = any() } returns Unit
        every { anyConstructed<NsdServiceInfo>().setAttribute(any(), any()) } returns Unit

        every { nsdManager.registerService(any(), any(), any()) } answers {
            val info = firstArg<NsdServiceInfo>()
            val listener = thirdArg<NsdManager.RegistrationListener>()
            registeredNames.add(info.serviceName)
            registeredListeners.add(listener)
        }
    }

    @After
    fun tearDown() {
        unmockkConstructor(NsdServiceInfo::class)
    }

    @Test
    fun `rapid A to B to A rename waits for A unregister before re-registering A`() {
        var currentName = "Grupetto"
        val advertiser = DirConMdnsAdvertiser(context) { currentName }

        // Initial registration of A.
        advertiser.start(8081, listOf("1826"), "1909")
        assertEquals(listOf("Grupetto"), registeredNames)
        val listenerA = registeredListeners.first()

        // Rename A -> B starts unregistering A and defers B.
        currentName = "Bike+ 1909"
        advertiser.start(8081, listOf("1826"), "1909")
        verify(exactly = 1) { nsdManager.unregisterService(listenerA) }
        assertEquals(1, registeredNames.size)

        // Rapid rename B -> A before A's unregister callback arrives must still wait.
        currentName = "Grupetto"
        advertiser.start(8081, listOf("1826"), "1909")
        assertEquals(1, registeredNames.size)

        // Once A finishes unregistering, the latest target (A) registers cleanly.
        listenerA.onServiceUnregistered(mockk(relaxed = true))
        assertEquals(listOf("Grupetto", "Grupetto"), registeredNames)

        advertiser.stop()
    }

    @Test
    fun `stale onServiceRegistered after stop immediately unregisters orphaned listener`() {
        val advertiser = DirConMdnsAdvertiser(context) { "Grupetto" }
        advertiser.start(8081, listOf("1826"), "1909")
        val listener = registeredListeners.single()

        // Simulate stop() racing registerService() so the first unregister failed/was skipped.
        every { nsdManager.unregisterService(listener) } throws IllegalArgumentException("not registered yet")
        advertiser.stop()

        // Now NsdManager delivers onServiceRegistered for that stale listener.
        every { nsdManager.unregisterService(listener) } returns Unit
        val info = mockk<NsdServiceInfo>(relaxed = true)
        every { info.serviceName } returns "Grupetto"
        listener.onServiceRegistered(info)

        verify(atLeast = 2) { nsdManager.unregisterService(listener) }
    }
}
