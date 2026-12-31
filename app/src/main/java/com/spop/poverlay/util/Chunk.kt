package com.spop.poverlay.util

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlin.math.min
import kotlin.time.Duration

private const val MAX_CATCH_UP_WINDOW_MS = 5_000L

/**
 * Collects upstream items into sliding windows of length [size], advancing by [step] elements
 * after each window and applying [transform] to each emitted window.
 *
 * The [List] passed to [transform] is a reusable live window view valid only during the call
 * (avoiding per-sample list copies inside sensor pipelines); callers that need to retain it
 * beyond [transform] must copy it themselves.
 *
 * When [partialWindows] is true, trailing windows shorter than [size] are drained after upstream
 * completion using the same [step] advance.
 */
@FlowPreview
fun <T, R> Flow<T>.windowed(
    size: Int,
    step: Int,
    partialWindows: Boolean,
    transform: suspend (List<T>) -> R,
): Flow<R> {
    require(size > 0) { "Window size must be greater than 0, was $size" }
    require(step > 0) { "Window step must be greater than 0, was $step" }

    return flow {
        val buffer = ArrayDeque<T>(size)
        var toSkip = 0

        collect { item ->
            if (toSkip > 0) {
                toSkip--
                return@collect
            }
            buffer.addLast(item)
            if (buffer.size == size) {
                emit(transform(buffer))
                val dropCount = min(step, buffer.size)
                repeat(dropCount) { buffer.removeFirst() }
                if (step > size) {
                    toSkip = step - size
                }
            }
        }

        if (partialWindows) {
            while (buffer.isNotEmpty()) {
                emit(transform(buffer))
                val dropCount = min(step, buffer.size)
                repeat(dropCount) { buffer.removeFirst() }
            }
        }
    }
}

/**
 * Emits ticks aligned to multiples of [period] according to [clockMillis].
 *
 * When [catchUp] is true, missed grid boundaries up to 5 seconds behind the clock are emitted
 * without delay; larger stalls resynchronize to the next future grid boundary.
 */
fun alignedTickerFlow(
    period: Duration,
    catchUp: Boolean = true,
    clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
): Flow<Unit> {
    val periodMillis = period.inWholeMilliseconds
    require(periodMillis > 0L) { "Ticker period must be greater than 0 ms, was $period" }

    return flow {
        var next = (clockMillis() / periodMillis + 1L) * periodMillis
        while (currentCoroutineContext().isActive) {
            var now = clockMillis()
            while (now < next) {
                delay(next - now)
                now = clockMillis()
            }
            emit(Unit)
            next += periodMillis
            if ((!catchUp && next <= now) || (now - next > MAX_CATCH_UP_WINDOW_MS)) {
                next = (now / periodMillis + 1L) * periodMillis
            }
        }
    }
}
