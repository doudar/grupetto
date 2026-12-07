package com.spop.poverlay.sensor.interfaces

import com.spop.poverlay.util.calculateSpeedFromPelotonV1Power
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Distinguishes the kind of Peloton hardware backing a [SensorInterface]. */
enum class DeviceType { Bike, Tread }

interface SensorInterface {
    val treadInterlockStatus: Flow<com.spop.poverlay.control.TreadInterlockStatus>
        get() = flowOf(com.spop.poverlay.control.TreadInterlockStatus.Unknown)
    val treadGradeControl: com.spop.poverlay.control.TreadGradeControl? get() = null
    val bikeControl: com.spop.poverlay.control.BikeControl? get() = null
    val power: Flow<Float>
    /** Display and broadcasts share selected watts; ERG has separate pedal feedback. */
    val displayPower: Flow<com.spop.poverlay.sensor.power.PowerDisplay>
        get() = power.map { com.spop.poverlay.sensor.power.PowerDisplay(it) }
    /** Native watts remain available for comparison when an external meter supplies [power]. */
    val nativePower: Flow<Float> get() = power
    val usesExternalPower: Flow<Boolean> get() = flowOf(false)
    val cadence: Flow<Float>
    val resistance: Flow<Float>
    val speed
        get() = power.map(::calculateSpeedFromPelotonV1Power)

    /** Incline (percent grade). Meaningful only for treadmills; bikes report none. */
    val incline: Flow<Float>
        get() = flowOf(0f)

    /** The kind of device backing this interface. Defaults to [DeviceType.Bike]. */
    val deviceType: DeviceType
        get() = DeviceType.Bike

    /**
     * Reactive view of [deviceType]. Fixed interfaces emit their single type. Detection
     * is platform-based and synchronous, so the correct interface is chosen at construction
     * and the type never changes at runtime; this stays a Flow so the overlay can observe
     * it uniformly.
     */
    val deviceTypeFlow: Flow<DeviceType>
        get() = flowOf(deviceType)
}
