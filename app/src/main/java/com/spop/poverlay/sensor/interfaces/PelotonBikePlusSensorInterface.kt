package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.os.SystemClock
import com.spop.poverlay.BuildConfig
import com.spop.poverlay.ConfigurationRepository
import com.spop.poverlay.control.BikeControl
import com.spop.poverlay.control.BikeSample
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

/** All eligible Bike+ connections drive the same trainer with the rider's saved tuning. */
internal fun configuredBikeControl(context: Context, write: (Int) -> Boolean) =
    BikeControl(true, SystemClock::elapsedRealtime, write).apply {
        if (BuildConfig.DEBUG) trace = { Timber.tag("ErgTrace").d(it) }
        val preferences = context.getSharedPreferences(ConfigurationRepository.SharedPrefsName, Context.MODE_PRIVATE)
        tune(preferences.getInt("bikeShiftSize", 2), preferences.getFloat("bikeProportionalGain", .007f),
            preferences.getInt("bikeWattsPerShift", 10), preferences.getFloat("bikeInclineSensitivity", 2f),
            preferences.getInt("bikeRampRate", BikeControl.RAMP_RATE_DEFAULT))
    }

internal suspend fun BikeControl.runTicks() {
    while (currentCoroutineContext().isActive) {
        tick()
        delay(100)
    }
}

internal suspend fun withBikePlus(
    context: Context,
    onSample: (BikeSample?) -> Unit,
    flatiron: Boolean = false,
    consume: suspend (BikePlusCombinedSensor, BikeServiceEndpoint?) -> Unit,
) = withBikeService({ getV2Binder(context) }) { binding ->
    check(readBikeDescriptor(binding.binder) == SERVICE_ACTION) { "Unexpected Bike+ interface" }
    val sensor = BikePlusCombinedSensor(binding.binder, flatiron, onSample)
    try {
        sensor.start()
        consume(sensor, binding.componentName?.let { BikeServiceEndpoint(it.packageName, it.className, SERVICE_ACTION) })
    } finally {
        sensor.stop()
    }
}
