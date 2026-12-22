package com.spop.poverlay.sensor.metrics

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import com.spop.poverlay.sensor.discovery.BikeTelemetrySample
import com.spop.poverlay.sensor.interfaces.EquipmentReader
import com.spop.poverlay.sensor.interfaces.NATIVE_SOURCE
import com.spop.poverlay.sensor.interfaces.bikeFrame
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map

private const val CALLBACK = "com.onepeloton.workoutservices.metrics.IMetricsServiceCallback"

@Suppress("DEPRECATION")
private fun Any?.field(key: String): Any? = when (this) {
    is Map<*, *> -> this[key]
    is Bundle -> get(key)
    else -> null
}

internal fun bikeMetrics(metrics: Any): BikeTelemetrySample? {
    fun current(key: String) = (metrics.field(key).field("current") as? Number)?.toFloat()
    return BikeTelemetrySample(
        current("power") ?: return null,
        current("cadence") ?: return null,
        current("resistance") ?: return null,
    ).takeIf { it.plausible() }
}

/** One subscription for the whole session. Never carry a missing field over from an older update. */
internal class MetricsSensor : EquipmentReader() {
    private val samples = MutableSharedFlow<BikeTelemetrySample>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val power = samples.map { it.watts }
    override val cadence = samples.map { it.rpm }
    override val resistance = samples.map { it.resistance }
    @Volatile var waitingReason = "No callbacks"
        private set

    private val listener = Callback(this)
    val callback: IBinder get() = listener
    fun detach() { listener.sensor = null }

    private fun update(data: Parcel) {
        val sample = try {
            val event = if (data.readInt() != 0) data.readBundle(javaClass.classLoader) else null
            val type = event.field("metrics_callback_type_name")
            val metrics = event.field("metrics_bike_map")
            if ((type != null && type != "METRICS") || metrics == null) {
                waitingReason = "No bike data"
                return
            }
            bikeMetrics(metrics) ?: run {
                waitingReason = "Invalid bike data"
                return
            }
        } catch (_: RuntimeException) {
            // A firmware-specific Parcelable can make even unrelated Bundle fields unreadable.
            waitingReason = "Unreadable data"
            return
        }
        samples.tryEmit(sample)
        publishFrame {
            bikeFrame(NATIVE_SOURCE, sample.watts, sample.rpm.roundToInt(), sample.resistance.roundToInt())
        }
    }

    private class Callback(@Volatile var sensor: MetricsSensor?) : Binder() {
        init { attachInterface(null, CALLBACK) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(CALLBACK)
            sensor?.update(data)
            reply?.writeNoException()
            return true
        }
    }
}
