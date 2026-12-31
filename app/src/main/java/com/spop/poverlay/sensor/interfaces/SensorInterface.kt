package com.spop.poverlay.sensor.interfaces

import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.sensor.power.PowerDisplay
import com.spop.poverlay.util.calculateSpeedFromPelotonV1Power
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Classifies the fitness machine type represented by a [SensorInterface].
 */
enum class DeviceType {
    Bike,
    Tread,
    Diagnostics,
}

/**
 * Common telemetry contract exposed by all bike, tread, and diagnostic sensor backends.
 */
interface SensorInterface {
    val diagnosticsOnly: Boolean
        get() = false

    val bikeControl: BikeControl?
        get() = null

    /** Whether the selected equipment can advertise FTMS targets, independent of sample freshness. */
    val supportsTrainerTargets: Boolean
        get() = deviceType == DeviceType.Bike && bikeControl?.supported == true
    val power: Flow<Float>

    val displayPower: Flow<PowerDisplay>
        get() = power.map { PowerDisplay(it) }

    val nativePower: Flow<Float>
        get() = power

    val usesExternalPower: Flow<Boolean>
        get() = flowOf(false)

    val cadence: Flow<Float>

    val resistance: Flow<Float>

    val holdReadingsUntilMs: Long
        get() = 0L

    val speed: Flow<Float>
        get() = power.map(::calculateSpeedFromPelotonV1Power)

    val incline: Flow<Float>
        get() = flowOf(0f)

    val deviceType: DeviceType
        get() = DeviceType.Bike

    val deviceTypeFlow: Flow<DeviceType>
        get() = flowOf(deviceType)
}
