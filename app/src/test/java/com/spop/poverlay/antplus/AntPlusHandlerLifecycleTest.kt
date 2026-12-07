package com.spop.poverlay.antplus

import android.content.Context
import android.os.IBinder
import android.os.SystemClock
import com.dsi.ant.AntService
import com.dsi.ant.channel.AntChannel
import com.dsi.ant.channel.AntChannelProvider
import com.dsi.ant.channel.IAntChannelEventHandler
import com.dsi.ant.message.fromant.MessageFromAntType
import com.dsi.ant.message.ipc.AntMessageParcel
import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.control.ControlMode
import io.mockk.*
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.assertThrows
import org.junit.Assert.assertEquals

class AntPlusHandlerLifecycleTest {
    private val context = mockk<Context>(relaxed = true)
    private val scope = CoroutineScope(SupervisorJob())
    private lateinit var handler: AntPlusHandler

    @Before fun setup() {
        mockkStatic(SystemClock::class, AntService::class)
        every { SystemClock.elapsedRealtime() } returns 0L
        every { AntService.bindService(context, any()) } returns true
        handler = AntPlusHandler(context, "Test", scope)
    }

    @After fun cleanup() {
        scope.cancel()
        handler.shutdown()
        unmockkStatic(SystemClock::class, AntService::class)
    }

    @Test fun `disconnect still releases binding exactly once at shutdown`() {
        handler.initialize()
        handler.onServiceDisconnected(null)
        handler.shutdown()
        handler.shutdown()
        verify(exactly = 1) { context.unbindService(handler) }
    }

    @Test fun `late connection after shutdown is ignored`() {
        handler.initialize()
        handler.shutdown()
        val binder = mockk<IBinder>()
        handler.onServiceConnected(null, binder)
        verify { binder wasNot Called }
        verify(exactly = 1) { context.unbindService(handler) }
    }

    @Test fun `null binder is still unbound on shutdown`() {
        handler.initialize()
        handler.onServiceConnected(null, null)
        handler.shutdown()
        verify(exactly = 1) { context.unbindService(handler) }
    }

    @Test fun `failed bind is reported to session owner`() {
        every { AntService.bindService(context, any()) } returns false
        assertThrows(IllegalStateException::class.java) { handler.initialize() }
    }

    @Test fun `cancelled scope cannot bind or retry`() {
        scope.cancel()
        handler.initialize()
        handler.retryChannelSetupIfNeeded()
        verify(exactly = 0) { AntService.bindService(any(), any()) }
    }

    @Test fun `closed trainer listener cannot change resistance on a reopened channel`() = runBlocking {
        val control = BikeControl(true, { 1000L }) { true }
        control.acceptSample(BikeSample(150f, 80f, 40, 1000))
        handler = spyk(handler, recordPrivateCalls = true)
        handler.enableFitnessEquipment(control)
        val provider = mockk<AntChannelProvider>()
        val first = mockk<AntChannel>(relaxed = true)
        val second = mockk<AntChannel>(relaxed = true)
        val listeners = mutableListOf<IAntChannelEventHandler>()
        every { first.setChannelEventHandler(capture(listeners)) } just Runs
        every { second.setChannelEventHandler(capture(listeners)) } just Runs
        every { handler["acquireChannelByNetworkId"](provider, 1) } returnsMany listOf(first, second)
        val setup = AntPlusHandler::class.java.getDeclaredMethod("setupFitnessChannel", AntChannelProvider::class.java)
            .apply { isAccessible = true }
        fun command(listener: IAntChannelEventHandler, page: Int, low: Int, high: Int) {
            val data = byteArrayOf(0, page.toByte(), -1, -1, -1, -1, -1, low.toByte(), high.toByte())
            listener.onReceiveMessage(MessageFromAntType.ACKNOWLEDGED_DATA, AntMessageParcel(0x4F, data))
        }
        suspend fun awaitMode(mode: ControlMode) = withTimeout(5000) {
            while (control.state.value.mode != mode) delay(10)
        }
        setup.invoke(handler, provider)
        verify { first.setPeriod(8192); first.open() }
        command(listeners[0], 49, 0xE8, 3)
        awaitMode(ControlMode.Erg)
        assertEquals(250, control.state.value.targetWatts)
        listeners[0].onChannelDeath()
        awaitMode(ControlMode.Manual)
        synchronized(handler) { setup.invoke(handler, provider) }
        command(listeners[0], 49, 0xB0, 4) // stale 300 W command
        command(listeners[1], 48, 255, 130)
        awaitMode(ControlMode.Resistance)
        assertEquals(250, control.state.value.targetWatts)
        assertEquals(65, control.state.value.targetResistance)
        handler.shutdown()
        assertEquals(ControlMode.Manual, control.state.value.mode)
        verify(exactly = 1) { first.release(); second.release() }
    }
}
