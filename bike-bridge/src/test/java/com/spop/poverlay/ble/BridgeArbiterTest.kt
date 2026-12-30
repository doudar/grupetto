package com.spop.poverlay.ble

import com.spop.poverlay.core.BridgeArbiterConfig
import com.spop.poverlay.core.BridgeRole
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeArbiterTest {
    private fun freePort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    @Test
    fun acquireReleaseAndReacquireSucceedsWithIncrementingEpoch() {
        val port = freePort()
        val first = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.PASSIVE_BRIDGE, ownerId = "grupetto"),
            sleepMs = {},
        )
        val second = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.PASSIVE_BRIDGE, ownerId = "grupetto-2"),
            sleepMs = {},
        )
        try {
            val r1 = first.acquire {}
            assertTrue(r1 is BridgeLeaseResult.Acquired)
            first.release()
            // Double release must be idempotent.
            first.release()

            val r2 = second.acquire {}
            assertTrue(r2 is BridgeLeaseResult.Acquired)
            assertNotEquals((r1 as BridgeLeaseResult.Acquired).epoch, (r2 as BridgeLeaseResult.Acquired).epoch)
        } finally {
            first.release()
            second.release()
        }
    }

    @Test
    fun activeWorkoutCooperativelyYieldsPassiveBridgeAfterSynchronousTeardown() {
        val port = freePort()
        val teardownFinishedBeforeAcquire = AtomicBoolean(false)
        val passive = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.PASSIVE_BRIDGE, ownerId = "grupetto"),
            sleepMs = {},
        )
        val workout = BridgeArbiter(
            BridgeArbiterConfig(
                enabled = true,
                port = port,
                role = BridgeRole.ACTIVE_WORKOUT,
                ownerId = "openride",
                handoffCooldownMs = 20L,
            ),
            sleepMs = { Thread.sleep(it) },
        )
        try {
            assertTrue(
                passive.acquire {
                    Thread.sleep(30L)
                    teardownFinishedBeforeAcquire.set(true)
                } is BridgeLeaseResult.Acquired
            )
            val result = workout.acquire {}
            assertTrue("Expected ACTIVE_WORKOUT to acquire after yield, got $result", result is BridgeLeaseResult.Acquired)
            assertTrue("Passive GATT teardown must complete before requester acquires", teardownFinishedBeforeAcquire.get())
        } finally {
            passive.release()
            workout.release()
        }
    }

    @Test
    fun silentClientDoesNotStallValidYieldHandshake() {
        val port = freePort()
        val yielded = CountDownLatch(1)
        val passive = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.PASSIVE_BRIDGE, ownerId = "grupetto"),
            sleepMs = {},
        )
        val workout = BridgeArbiter(
            BridgeArbiterConfig(
                enabled = true,
                port = port,
                role = BridgeRole.ACTIVE_WORKOUT,
                ownerId = "openride",
                handoffCooldownMs = 10L,
            ),
            sleepMs = { Thread.sleep(it) },
        )
        var silentSocket: Socket? = null
        try {
            assertTrue(passive.acquire { yielded.countDown() } is BridgeLeaseResult.Acquired)
            // Connect a client that sends nothing and holds the connection open.
            silentSocket = Socket("127.0.0.1", port)
            val result = workout.acquire {}
            assertTrue("Silent client must not block valid YIELD, got $result", result is BridgeLeaseResult.Acquired)
            assertTrue(yielded.await(2, TimeUnit.SECONDS))
        } finally {
            runCatching { silentSocket?.close() }
            passive.release()
            workout.release()
        }
    }

    @Test
    fun equalOrLowerPriorityReturnsHeldByPeerWithoutPreempting() {
        val port = freePort()
        val workout1 = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.ACTIVE_WORKOUT, ownerId = "openride-1"),
            sleepMs = {},
        )
        val passive = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.PASSIVE_BRIDGE, ownerId = "grupetto"),
            sleepMs = {},
        )
        val workout2 = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.ACTIVE_WORKOUT, ownerId = "openride-2"),
            sleepMs = {},
        )
        try {
            assertTrue(workout1.acquire { error("Should not yield to equal or lower priority") } is BridgeLeaseResult.Acquired)

            val passiveRes = passive.acquire {}
            assertTrue(passiveRes is BridgeLeaseResult.HeldByPeer)
            assertEquals("ACTIVE_WORKOUT", (passiveRes as BridgeLeaseResult.HeldByPeer).peerRole)
            assertEquals("openride-1", passiveRes.peerOwnerId)

            val workout2Res = workout2.acquire {}
            assertTrue(workout2Res is BridgeLeaseResult.HeldByPeer)
            assertEquals("ACTIVE_WORKOUT", (workout2Res as BridgeLeaseResult.HeldByPeer).peerRole)
        } finally {
            workout1.release()
            passive.release()
            workout2.release()
        }
    }

    @Test
    fun unrelatedListenerOnPortFallsBackSafely() {
        val dummyServer = ServerSocket()
        dummyServer.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val port = dummyServer.localPort
        val dummyThread = thread(isDaemon = true) {
            runCatching {
                dummyServer.accept().use { conn ->
                    OutputStreamWriter(conn.getOutputStream(), Charsets.UTF_8).apply {
                        write("HTTP/1.1 400 Bad Request\r\n\r\n")
                        flush()
                    }
                }
            }
        }
        val arbiter = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.ACTIVE_WORKOUT, ownerId = "openride"),
            sleepMs = {},
        )
        try {
            val result = arbiter.acquire {}
            assertTrue("Expected FallbackAllowed on unrelated listener, got $result", result is BridgeLeaseResult.FallbackAllowed)
        } finally {
            arbiter.release()
            runCatching { dummyServer.close() }
            dummyThread.join(1000)
        }
    }

    @Test
    fun slowYieldTeardownRetriesBindInsteadOfFallingBackOpen() {
        val port = freePort()
        val teardownFinished = AtomicBoolean(false)
        val passive = BridgeArbiter(
            BridgeArbiterConfig(enabled = true, port = port, role = BridgeRole.PASSIVE_BRIDGE, ownerId = "grupetto"),
            sleepMs = {},
        )
        // Requester uses a short read timeout (80 ms) while peer teardown takes 200 ms, simulating
        // a >2 s GATT teardown timeout without slowing down the unit test suite.
        val workout = BridgeArbiter(
            BridgeArbiterConfig(
                enabled = true,
                port = port,
                role = BridgeRole.ACTIVE_WORKOUT,
                ownerId = "openride",
                handoffCooldownMs = 150L,
            ),
            sleepMs = { Thread.sleep(it) },
            yieldReadTimeoutMs = 80,
        )
        try {
            assertTrue(
                passive.acquire {
                    Thread.sleep(200L)
                    teardownFinished.set(true)
                } is BridgeLeaseResult.Acquired
            )
            val result = workout.acquire {}
            assertTrue("Expected Acquired after slow yield retry, got $result", result is BridgeLeaseResult.Acquired)
            assertTrue("Peer teardown must finish before workout acquires", teardownFinished.get())
        } finally {
            passive.release()
            workout.release()
        }
    }
}
