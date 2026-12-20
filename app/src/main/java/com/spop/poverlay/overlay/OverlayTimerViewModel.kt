package com.spop.poverlay.overlay

import android.text.format.DateUtils
import com.spop.poverlay.ConfigurationRepository
import com.spop.poverlay.util.alignedTickerFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.time.ExperimentalTime
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalTime::class)
open class OverlayTimerViewModel(
    private val configurationRepository: ConfigurationRepository,
    powerFlow: Flow<Float>,
    override val coroutineContext: CoroutineContext,
) : CoroutineScope {
    companion object {
        // Power threshold to consider the user is actively pedaling (in watts)
        private const val POWER_THRESHOLD = 5f
    }

    val showTimerWhenMinimized
        get() = configurationRepository.showTimerWhenMinimized
    val overlayItems
        get() = configurationRepository.overlayItems

    // Accumulated seconds (persists across pause/resume)
    private var accumulatedSeconds = 0L
    private val mutableAccumulatedSeconds = MutableStateFlow(0L)
    val elapsedSeconds = mutableAccumulatedSeconds.asStateFlow()

    // Timer is running when moving
    private val mutableTimerRunning = MutableStateFlow(false)
    val timerPaused = mutableTimerRunning.map { !it }.stateIn(
        this,
        SharingStarted.Eagerly,
        true
    )

    // Timer has started at least once this session
    private val mutableTimerStarted = MutableStateFlow(false)

    val timerLabel = combine(mutableTimerStarted, mutableAccumulatedSeconds) { started, seconds ->
        if (started) {
            DateUtils.formatElapsedTime(seconds)
        } else {
            "‒ ‒:‒ ‒"
        }
    }.stateIn(this, SharingStarted.Eagerly, "‒ ‒:‒ ‒")

    init {
        // Tick every second when timer is running. The ticker is aligned with the overlay's UI
        // tick, so the timer label updates in the same frame as the readouts.
        launch {
            alignedTickerFlow(period = 1.seconds).collect {
                if (mutableTimerRunning.value) {
                    accumulatedSeconds++
                    mutableAccumulatedSeconds.value = accumulatedSeconds
                }
            }
        }
    }

    /**
     * Called by OverlayService to observe movement state
     */
    fun observeMovement(isMoving: StateFlow<Boolean>, sessionReset: StateFlow<Long>) {
        launch {
            isMoving.collect { moving ->
                if (moving) {
                    // Start/resume timer when movement starts
                    mutableTimerStarted.value = true
                    mutableTimerRunning.value = true
                } else if (configurationRepository.autoPauseTimer.value) {
                    // Pause timer when movement stops
                    mutableTimerRunning.value = false
                }
            }
        }

        launch {
            configurationRepository.autoPauseTimer.drop(1).collect { autoPause ->
                if (autoPause && !isMoving.value) {
                    // Apply auto-pause immediately if re-enabled while stationary
                    mutableTimerRunning.value = false
                }
            }
        }

        launch {
            sessionReset.drop(1).collect {
                // Reset timer on session reset (5-minute inactivity)
                resetTimer()
            }
        }
    }

    fun onTimerTap() {
        // Manual tap toggles pause/resume
        if (mutableTimerStarted.value) {
            mutableTimerRunning.value = !mutableTimerRunning.value
        }
    }

    fun onTimerLongPress() {
        // Long press resets the timer
        resetTimer()
    }

    private fun resetTimer() {
        accumulatedSeconds = 0L
        mutableAccumulatedSeconds.value = 0L
        mutableTimerRunning.value = false
        mutableTimerStarted.value = false
    }
}
