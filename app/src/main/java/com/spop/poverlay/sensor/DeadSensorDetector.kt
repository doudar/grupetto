package com.spop.poverlay.sensor

import com.spop.poverlay.sensor.interfaces.SensorInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Monitors native bike sensor streams and emits a rate-limited signal on [deadSensorDetected]
 * whenever no native sample arrives for longer than [DeadSensorTimeout].
 */
class DeadSensorDetector(
    private val sensorInterface: SensorInterface,
    override val coroutineContext: CoroutineContext,
) : CoroutineScope {

    companion object {
        val DeadSensorTimeout: Duration = 10.seconds
        val DeadSensorWarningInterval: Duration = 5.minutes
        private const val NANOS_PER_MS = 1_000_000L
        private const val MIN_SLEEP_MS = 1_000L
    }

    private val _deadSensorDetected = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val deadSensorDetected: SharedFlow<Unit> = _deadSensorDetected.asSharedFlow()

    @Volatile
    private var lastSampleNanos: Long = System.nanoTime()

    init {
        // Watch nativePower rather than power: an external power meter must not hide a stalled
        // Peloton sensor service.
        monitorStream(sensorInterface.nativePower)
        monitorStream(sensorInterface.resistance)
        monitorStream(sensorInterface.cadence)
        startWatchdog()
    }

    private fun monitorStream(stream: Flow<Float>) {
        launch(Dispatchers.Default) {
            stream.collect {
                lastSampleNanos = System.nanoTime()
            }
        }
    }

    private fun startWatchdog() {
        launch(Dispatchers.Default) {
            val timeoutNanos = DeadSensorTimeout.inWholeNanoseconds
            val warningIntervalNanos = DeadSensorWarningInterval.inWholeNanoseconds
            var lastEmissionNanos: Long? = null

            while (isActive) {
                val nowNanos = System.nanoTime()
                val elapsedNanos = nowNanos - lastSampleNanos
                if (elapsedNanos <= timeoutNanos) {
                    val remainingMs = ((timeoutNanos - elapsedNanos) / NANOS_PER_MS)
                        .coerceAtLeast(MIN_SLEEP_MS)
                    delay(remainingMs)
                    continue
                }

                val previousEmissionNanos = lastEmissionNanos
                if (previousEmissionNanos == null || nowNanos - previousEmissionNanos > warningIntervalNanos) {
                    lastEmissionNanos = nowNanos
                    _deadSensorDetected.tryEmit(Unit)
                }
                val untilNextWarningMs = lastEmissionNanos?.let { prev ->
                    ((warningIntervalNanos - (nowNanos - prev)) / NANOS_PER_MS).coerceAtLeast(MIN_SLEEP_MS)
                } ?: MIN_SLEEP_MS
                // Wake at most every DeadSensorTimeout while dead (10x fewer wakeups than 1 s)
                // while still catching a fresh drop promptly if the sensor recovers in between.
                delay(minOf(untilNextWarningMs, DeadSensorTimeout.inWholeMilliseconds))
            }
        }
    }
}
