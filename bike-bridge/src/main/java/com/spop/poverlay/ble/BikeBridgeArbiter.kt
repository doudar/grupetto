package com.spop.poverlay.ble

import com.spop.poverlay.core.BridgeArbiterConfig
import com.spop.poverlay.core.BridgeRole
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.BindException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import timber.log.Timber

sealed class BridgeLeaseResult {
    data class Acquired(val epoch: Int) : BridgeLeaseResult()
    data class HeldByPeer(val peerRole: String, val peerOwnerId: String) : BridgeLeaseResult()
    data class FallbackAllowed(val reason: String) : BridgeLeaseResult()
}

/**
 * Kernel-enforced single-owner arbitration lock over `127.0.0.1:<port>`.
 *
 * If the owning app crashes or is OOM-killed, Android closes the listening socket immediately so
 * another Peloton app can take ownership with zero stale lock files. Higher-priority roles
 * ([BridgeRole.ACTIVE_WORKOUT]) can cooperatively ask a lower-priority [BridgeRole.PASSIVE_BRIDGE]
 * owner to tear down BLE GATT cleanly before taking over after a brief BLE stack cooldown.
 */
class BridgeArbiter(
    private val config: BridgeArbiterConfig,
    private val sleepMs: (Long) -> Unit = Thread::sleep,
    private val clockEpochSeconds: () -> Int = { (System.currentTimeMillis() / 1000L).toInt() },
    private val yieldReadTimeoutMs: Int = PEER_YIELD_READ_TIMEOUT_MS,
) {
    companion object {
        internal const val PROTOCOL_MAGIC = "OPENBIKE-ARBITER/1"
        private const val PEER_CONNECT_TIMEOUT_MS = 400
        private const val PEER_YIELD_READ_TIMEOUT_MS = 2_000
        private const val CLIENT_READ_TIMEOUT_MS = 500
        private const val RETRY_AFTER_REFUSED_MS = 50L
        private const val MAX_LINE_BYTES = 256
        private const val MAX_CONCURRENT_CLIENTS = 4
        private const val MAX_NEGOTIATE_ATTEMPTS = 3
        private val epochCounter = AtomicInteger(0)
    }

    private val lock = Any()
    private val running = AtomicBoolean(false)
    private val yielding = AtomicBoolean(false)
    private val clientSlots = Semaphore(MAX_CONCURRENT_CLIENTS)
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    @Volatile private var currentEpoch: Int = 0
    @Volatile private var boundPort: Int = config.port

    val localPort: Int get() = boundPort

    fun acquire(onYieldRequested: () -> Unit): BridgeLeaseResult {
        if (!config.enabled) {
            return BridgeLeaseResult.Acquired(nextEpoch())
        }
        synchronized(lock) {
            if (serverSocket != null && running.get()) {
                return BridgeLeaseResult.Acquired(currentEpoch)
            }
        }
        for (attempt in 1..MAX_NEGOTIATE_ATTEMPTS) {
            when (val bindResult = tryBind(onYieldRequested)) {
                is BindAttempt.Bound -> return BridgeLeaseResult.Acquired(bindResult.epoch)
                is BindAttempt.SecurityBlocked -> {
                    Timber.w("BridgeArbiter: loopback bind denied (%s); continuing without lock", bindResult.reason)
                    return BridgeLeaseResult.FallbackAllowed(bindResult.reason)
                }
                is BindAttempt.Failed -> {
                    Timber.w("BridgeArbiter: loopback bind error (%s); continuing without lock", bindResult.reason)
                    return BridgeLeaseResult.FallbackAllowed(bindResult.reason)
                }
                is BindAttempt.InUse -> {
                    when (val outcome = negotiateYield()) {
                        is YieldNegotiation.Yielded -> {
                            val cooldown = config.handoffCooldownMs.coerceAtLeast(0L)
                            if (cooldown > 0L) runCatching { sleepMs(cooldown) }
                        }
                        is YieldNegotiation.RetryBind -> {
                            if (outcome.delayMs > 0L) runCatching { sleepMs(outcome.delayMs) }
                        }
                        is YieldNegotiation.HeldByPeer -> {
                            return BridgeLeaseResult.HeldByPeer(outcome.role, outcome.ownerId)
                        }
                        is YieldNegotiation.UnrelatedListener -> {
                            // Only fall back when a listener answered with a non-arbiter protocol.
                            return BridgeLeaseResult.FallbackAllowed(outcome.reason)
                        }
                    }
                }
            }
        }
        return BridgeLeaseResult.HeldByPeer("UNKNOWN", "peer")
    }

    /** Idempotent release; safe to call from both yield teardown and explicit stop(). */
    fun release() {
        val socketToClose: ServerSocket?
        synchronized(lock) {
            running.set(false)
            socketToClose = serverSocket
            serverSocket = null
            acceptThread = null
        }
        runCatching { socketToClose?.close() }
    }

    private sealed class BindAttempt {
        data class Bound(val epoch: Int) : BindAttempt()
        object InUse : BindAttempt()
        data class SecurityBlocked(val reason: String) : BindAttempt()
        data class Failed(val reason: String) : BindAttempt()
    }

    private sealed class YieldNegotiation {
        object Yielded : YieldNegotiation()
        data class RetryBind(val delayMs: Long) : YieldNegotiation()
        data class HeldByPeer(val role: String, val ownerId: String) : YieldNegotiation()
        data class UnrelatedListener(val reason: String) : YieldNegotiation()
    }

    private sealed class SendOutcome {
        data class Response(val line: String) : SendOutcome()
        object ConnectionRefused : SendOutcome()
        data class TimeoutOrEof(val reason: String) : SendOutcome()
    }

    private fun tryBind(onYieldRequested: () -> Unit): BindAttempt {
        var socket: ServerSocket? = null
        return try {
            val loopback = InetAddress.getByName("127.0.0.1")
            socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(loopback, config.port), 4)
            val boundSocket = socket
            val epoch = nextEpoch()
            synchronized(lock) {
                serverSocket = boundSocket
                boundPort = boundSocket.localPort
                currentEpoch = epoch
                yielding.set(false)
                running.set(true)
                acceptThread = thread(
                    start = true,
                    isDaemon = true,
                    name = "BridgeArbiter-${config.ownerId}-${boundSocket.localPort}",
                ) {
                    acceptLoop(boundSocket, epoch, onYieldRequested)
                }
            }
            Timber.i(
                "BridgeArbiter: acquired lock on 127.0.0.1:%d role=%s owner=%s epoch=%d",
                boundSocket.localPort, config.role.name, config.ownerId, epoch
            )
            BindAttempt.Bound(epoch)
        } catch (_: BindException) {
            runCatching { socket?.close() }
            BindAttempt.InUse
        } catch (e: SecurityException) {
            runCatching { socket?.close() }
            BindAttempt.SecurityBlocked(e.message ?: "SecurityException")
        } catch (e: Exception) {
            runCatching { socket?.close() }
            BindAttempt.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun negotiateYield(): YieldNegotiation {
        val response = when (val result = sendCommand("YIELD ${config.role.priority} ${sanitizeToken(config.ownerId)}")) {
            is SendOutcome.Response -> result.line
            is SendOutcome.ConnectionRefused -> {
                // Peer likely just closed its listening socket between tryBind() and connect().
                return YieldNegotiation.RetryBind(RETRY_AFTER_REFUSED_MS)
            }
            is SendOutcome.TimeoutOrEof -> {
                // Peer may still be finishing a slow BLE/DirCon teardown or be temporarily saturated.
                // Never fail open to dual-owner BLE; retry binding after cooldown instead.
                Timber.w("BridgeArbiter: peer yield did not reply cleanly (%s); retrying bind", result.reason)
                return YieldNegotiation.RetryBind(config.handoffCooldownMs.coerceAtLeast(RETRY_AFTER_REFUSED_MS))
            }
        }

        val parts = response.trim().split(' ')
        if (parts.isEmpty() || parts[0] != PROTOCOL_MAGIC) {
            Timber.w("BridgeArbiter: unrelated listener on port %d; continuing without lock", config.port)
            return YieldNegotiation.UnrelatedListener("Unrelated listener on port ${config.port}")
        }
        return when (parts.getOrNull(1)) {
            "YIELDING" -> YieldNegotiation.Yielded
            "BUSY" -> {
                val peerRole = parts.getOrNull(2) ?: "UNKNOWN"
                val peerOwner = parts.getOrNull(3) ?: "unknown"
                Timber.i("BridgeArbiter: port %d held by %s (%s)", config.port, peerOwner, peerRole)
                YieldNegotiation.HeldByPeer(peerRole, peerOwner)
            }
            else -> YieldNegotiation.UnrelatedListener("Unexpected arbiter response: $response")
        }
    }

    private fun sendCommand(command: String): SendOutcome {
        return try {
            Socket().use { client ->
                client.soTimeout = yieldReadTimeoutMs
                client.connect(InetSocketAddress("127.0.0.1", config.port), PEER_CONNECT_TIMEOUT_MS)
                val writer = OutputStreamWriter(client.getOutputStream(), Charsets.UTF_8)
                writer.write("$PROTOCOL_MAGIC $command\n")
                writer.flush()
                val line = readBoundedLine(client.getInputStream())
                if (line != null) SendOutcome.Response(line) else SendOutcome.TimeoutOrEof("EOF")
            }
        } catch (_: ConnectException) {
            SendOutcome.ConnectionRefused
        } catch (e: SocketTimeoutException) {
            SendOutcome.TimeoutOrEof(e.message ?: "timeout")
        } catch (e: Exception) {
            Timber.w(e, "BridgeArbiter: failed contacting peer on 127.0.0.1:%d", config.port)
            SendOutcome.TimeoutOrEof(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun acceptLoop(socket: ServerSocket, epoch: Int, onYieldRequested: () -> Unit) {
        while (running.get() && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: SocketException) {
                break
            } catch (e: Exception) {
                if (running.get()) Timber.w(e, "BridgeArbiter accept error")
                break
            }
            if (!clientSlots.tryAcquire()) {
                runCatching { client.close() }
                continue
            }
            // Handle each peer off the accept thread so a silent client cannot stall handoffs.
            thread(start = true, isDaemon = true, name = "BridgeArbiter-Client-${config.ownerId}") {
                try {
                    handleClient(client, epoch, onYieldRequested)
                } finally {
                    clientSlots.release()
                }
            }
        }
    }

    private fun handleClient(client: Socket, epoch: Int, onYieldRequested: () -> Unit) {
        try {
            client.use { conn ->
                conn.soTimeout = CLIENT_READ_TIMEOUT_MS
                val line = readBoundedLine(conn.getInputStream())?.trim() ?: return
                val parts = line.split(' ')
                if (parts.firstOrNull() != PROTOCOL_MAGIC) return
                val writer = OutputStreamWriter(conn.getOutputStream(), Charsets.UTF_8)
                val safeOwner = sanitizeToken(config.ownerId)
                when (parts.getOrNull(1)) {
                    "PING" -> {
                        writer.write("$PROTOCOL_MAGIC OWNER ${config.role.name} $safeOwner $epoch\n")
                        writer.flush()
                    }
                    "YIELD" -> {
                        val reqPriority = parts.getOrNull(2)?.toIntOrNull() ?: 0
                        val reqOwner = parts.getOrNull(3) ?: "unknown"
                        if (reqPriority > config.role.priority && yielding.compareAndSet(false, true)) {
                            Timber.i(
                                "BridgeArbiter: yielding lock to %s (priority %d > %d)",
                                reqOwner, reqPriority, config.role.priority
                            )
                            // Run full BLE/GATT teardown synchronously BEFORE releasing the
                            // listening socket and replying YIELDING, guaranteeing zero overlap.
                            runCatching { onYieldRequested() }
                                .onFailure { Timber.w(it, "BridgeArbiter yield teardown failed") }
                            release()
                            writer.write("$PROTOCOL_MAGIC YIELDING\n")
                            writer.flush()
                        } else {
                            writer.write("$PROTOCOL_MAGIC BUSY ${config.role.name} $safeOwner\n")
                            writer.flush()
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Timber.d(e, "BridgeArbiter client handler finished with error")
        }
    }

    private fun readBoundedLine(input: InputStream): String? {
        val buf = ByteArray(MAX_LINE_BYTES)
        var count = 0
        while (count < MAX_LINE_BYTES) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                buf[count++] = b.toByte()
            }
        }
        return if (count == 0) null else String(buf, 0, count, Charsets.UTF_8)
    }

    internal fun nextEpoch(): Int {
        while (true) {
            val prev = epochCounter.get()
            val seed = clockEpochSeconds()
            val candidate = if (seed > prev) seed else prev + 1
            val next = if (candidate == 0) 1 else candidate
            if (epochCounter.compareAndSet(prev, next)) return next
        }
    }

    private fun sanitizeToken(value: String): String =
        value.trim().replace(Regex("\\s+"), "_").ifEmpty { "unknown" }
}
