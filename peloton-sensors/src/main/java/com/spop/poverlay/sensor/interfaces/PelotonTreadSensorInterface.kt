package com.spop.poverlay.sensor.interfaces

import android.content.Context
import com.spop.poverlay.sensor.discovery.readBikeDescriptor
import com.spop.poverlay.sensor.tread.SERVICE_ACTION
import com.spop.poverlay.sensor.tread.TreadCombinedSensor
import com.spop.poverlay.sensor.tread.getTreadBinder
import kotlinx.coroutines.withTimeout

/** Tread owns its binding so stop can unregister the callback before unbinding. */
internal suspend fun withTread(context: Context, consume: suspend (SensorInterface) -> Unit) {
    var sensor: TreadCombinedSensor? = null
    try {
        val connected = withTimeout(4_000) {
            val binding = getTreadBinder(context)
            TreadCombinedSensor(binding.binder, context, binding.connection).also {
                sensor = it
                check(readBikeDescriptor(binding.binder) == SERVICE_ACTION) { "Unexpected Tread interface" }
            }
        }
        connected.start()
        consume(connected)
    } finally {
        sensor?.stop()
    }
}
