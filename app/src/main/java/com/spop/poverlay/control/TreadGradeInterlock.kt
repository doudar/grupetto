package com.spop.poverlay.control

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

enum class TreadInterlockStatus { Unknown, Locked, KeyRemoved, UnlockedWithKey }

/** One instance per Tread binding. The submission check and input updates share the same lock. */
class TreadGradeInterlock(private val clock: () -> Long) {
    private val observed = MutableStateFlow(TreadInterlockStatus.Unknown)
    private var receivedAt = 0L
    private var packetTime = Long.MIN_VALUE
    private var lockEvent: Int? = null
    private var closed = false

    // Only a visible status consumer needs an expiry timer. Identical samples simply renew the deadline.
    val status = observed.flatMapLatest { value ->
        if (value == TreadInterlockStatus.Unknown) flowOf(value) else flow {
            if (remainingOrExpire(value) > 0) emit(value)
            while (true) {
                val remaining = remainingOrExpire(value)
                if (remaining == 0L) break
                delay(remaining)
            }
        }
    }

    private fun remainingMillis(): Long {
        val age = clock() - receivedAt
        return if (age in 0 until 1500L) 1500L - age else 0L
    }

    @Synchronized private fun remainingOrExpire(expected: TreadInterlockStatus): Long {
        if (observed.value != expected) return 0
        val remaining = remainingMillis()
        if (remaining == 0L) observed.value = TreadInterlockStatus.Unknown
        return remaining
    }

    /** Returns whether the packet continues a fresh, unlocked workout. */
    @Synchronized fun sample(timestamp: Long, lock: Int, key: Int): Boolean {
        if (closed) return false
        if (timestamp <= packetTime || timestamp <= 0) {
            observed.value = TreadInterlockStatus.Unknown
            return false
        }
        val continuous = packetTime == Long.MIN_VALUE || remainingMillis() > 0
        packetTime = timestamp
        receivedAt = clock()
        observed.value = when {
            lock == 1 || lockEvent == 1 -> TreadInterlockStatus.Locked
            key == 0 -> TreadInterlockStatus.KeyRemoved
            lock != 0 || key != 1 || (lockEvent != null && lockEvent != 0) -> TreadInterlockStatus.Unknown
            else -> TreadInterlockStatus.UnlockedWithKey
        }
        return continuous && observed.value == TreadInterlockStatus.UnlockedWithKey
    }

    @Synchronized fun lockChanged(raw: Int) {
        if (closed) return
        lockEvent = raw
        receivedAt = clock()
        // Even an explicit unlock needs a subsequent telemetry packet confirming both fields.
        observed.value = if (raw == 1) TreadInterlockStatus.Locked else TreadInterlockStatus.Unknown
    }

    @Synchronized fun invalidate() { observed.value = TreadInterlockStatus.Unknown }

    @Synchronized fun close() {
        closed = true
        invalidate()
    }

    @Synchronized fun submit(send: () -> Boolean): Boolean =
        observed.value == TreadInterlockStatus.UnlockedWithKey && remainingMillis() > 0 && send()
}
