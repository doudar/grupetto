package com.spop.poverlay.sensor.metrics

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import com.spop.poverlay.sensor.discovery.BikeTelemetrySample
import com.spop.poverlay.sensor.interfaces.EquipmentReader
import com.spop.poverlay.sensor.interfaces.bikeFrame
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.map
import org.afferfree.client.AfferFree

private const val CALLBACK = "com.onepeloton.workoutservices.metrics.IMetricsServiceCallback"

@Suppress("DEPRECATION")
internal fun Any?.field(key: String): Any? = when (this) {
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

    val callback = MetricsCallback(::update)
    fun detach() = callback.detach()

    private fun update(data: Parcel) {
        val sample = try {
            val event = data.metricsEvent()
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
            bikeFrame(AfferFree.METRICS_SERVICE, sample.watts, sample.rpm.roundToInt(), sample.resistance.roundToInt())
        }
    }
}

internal fun Parcel.metricsEvent(): Bundle? =
    if (readInt() != 0) readBundle(MetricsCallback::class.java.classLoader) else null

internal class MetricsCallback(@Volatile private var receive: ((Parcel) -> Unit)?) : Binder() {
    init { attachInterface(null, CALLBACK) }
    fun detach() { receive = null }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(CALLBACK)
        receive?.invoke(data)
        reply?.writeNoException()
        return true
    }
}
