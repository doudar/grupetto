package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.os.SystemClock
import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.core.CoreStorageConstants
import com.spop.poverlay.sensor.discovery.BikeServiceEndpoint
import com.spop.poverlay.sensor.discovery.readBikeDescriptor
import com.spop.poverlay.sensor.v2.BikePlusCombinedSensor
import com.spop.poverlay.sensor.v2.SERVICE_ACTION
import com.spop.poverlay.sensor.v2.getV2Binder
import com.spop.poverlay.sensor.withBikeService
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import timber.log.Timber

private const val DEFAULT_SHIFT_SIZE = 2
private const val DEFAULT_PROPORTIONAL_GAIN = 0.007f
private const val DEFAULT_WATTS_PER_SHIFT = 10
private const val DEFAULT_INCLINE_SENSITIVITY = 2f
private const val BIKE_CONTROL_TICK_MS = 100L

/**
 * Creates a [BikeControl] instance configured from stored rider tuning preferences.
 */
internal fun configuredBikeControl(
    context: Context,
    debugTrace: Boolean = false,
    write: (Int) -> Boolean,
): BikeControl {
    val control = BikeControl(true, SystemClock::elapsedRealtime, write)
    if (debugTrace) {
        control.trace = { Timber.tag("ErgTrace").d(it) }
    }
    val prefs = context.getSharedPreferences(
        CoreStorageConstants.ConfigurationPrefsName,
        Context.MODE_PRIVATE,
    )
    control.tune(
        prefs.getInt(CoreStorageConstants.BikeShiftSizeKey, DEFAULT_SHIFT_SIZE),
        prefs.getFloat(CoreStorageConstants.BikeProportionalGainKey, DEFAULT_PROPORTIONAL_GAIN),
        prefs.getInt(CoreStorageConstants.BikeWattsPerShiftKey, DEFAULT_WATTS_PER_SHIFT),
        prefs.getFloat(CoreStorageConstants.BikeInclineSensitivityKey, DEFAULT_INCLINE_SENSITIVITY),
        prefs.getInt(CoreStorageConstants.BikeRampRateKey, BikeControl.RAMP_RATE_DEFAULT),
    )
    return control
}

/**
 * Drives periodic [BikeControl.tick] updates until the calling coroutine is cancelled.
 */
internal suspend fun BikeControl.runTicks() {
    while (currentCoroutineContext().isActive) {
        tick()
        delay(BIKE_CONTROL_TICK_MS)
    }
}

/**
 * Binds to the Bike+ V2 service, validates its Binder interface descriptor, runs [consume]
 * against an active [BikePlusCombinedSensor], and guarantees cleanup on exit.
 */
internal suspend fun withBikePlus(
    context: Context,
    onSample: (BikeSample?) -> Unit,
    flatiron: Boolean = false,
    consume: suspend (BikePlusCombinedSensor, BikeServiceEndpoint?) -> Unit,
) {
    withBikeService({ getV2Binder(context) }) { binding ->
        val descriptor = readBikeDescriptor(binding.binder)
        check(descriptor == SERVICE_ACTION) {
            "Unexpected Bike+ binder descriptor: expected $SERVICE_ACTION, got $descriptor"
        }
        val endpoint = binding.componentName?.let { component ->
            BikeServiceEndpoint(component.packageName, component.className, SERVICE_ACTION)
        }
        val sensor = BikePlusCombinedSensor(binding.binder, flatiron, onSample)
        try {
            sensor.start()
            consume(sensor, endpoint)
        } finally {
            sensor.stop()
        }
    }
}
