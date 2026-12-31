package com.spop.poverlay.sensor.interfaces

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import timber.log.Timber

/**
 * Diagnostic [SensorInterface] stub that emits no telemetry samples on any stream.
 */
class DeadSensorInterface : SensorInterface {
    init {
        Timber.e("DeadSensorInterface initialized: no sensor values will be emitted")
    }

    override val power: Flow<Float> = emptyFlow()

    override val cadence: Flow<Float> = emptyFlow()

    override val resistance: Flow<Float> = emptyFlow()
}
