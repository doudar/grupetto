package com.spop.poverlay.sensor.metrics

import android.content.Context
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import com.spop.poverlay.sensor.discovery.readBikeDescriptor
import com.spop.poverlay.sensor.withBikeService
import com.spop.poverlay.util.isAuroraPlatform
import com.spop.poverlay.util.readPelotonPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** Keep only the shape of one event. Never retain the Bundle, combine events or emit readings. */
internal data class TreadFields(val speed: String, val incline: String, val numeric: Int)

internal fun treadFields(event: Any?): TreadFields? {
    val type = event.field("metrics_callback_type_name")
    if (type != null && type != "METRICS") return null
    val map = event.field("metrics_tread_map") ?: return null
    if (map !is Map<*, *> && map !is Bundle) return null
    var numeric = 0
    fun describe(key: String): String {
        val metric = map.field(key) ?: return "missing"
        val value = metric.field("current") ?: return "no current"
        if (value !is Number) return "non-numeric"
        if (!value.toDouble().isFinite()) return "non-finite"
        numeric++
        val unit = (metric.field("unit") ?: metric.field("units")) as? String
        val suffix = when (unit?.takeIf { it.length <= 7 }?.lowercase()) {
            "mph", "km/h", "kph", "m/s", "%", "percent" -> " $unit"
            else -> ""
        }
        val label = when (value) {
            is Double -> "Double"
            is Float -> "Float"
            is Int -> "Integer"
            is Long -> "Long"
            else -> "Number"
        }
        return label + suffix
    }
    return TreadFields(describe("speed"), describe("incline"), numeric)
}

internal data class TreadMetricsResult(val outcome: String, val fields: TreadFields? = null)

private class TreadObservation {
    private var callbacks = 0
    private var unreadable = 0
    private var best: TreadFields? = null
    private var receivedAt = 0L

    @Synchronized fun receive(data: Parcel) {
        callbacks++
        try {
            val fields = treadFields(data.metricsEvent()) ?: return
            if (fields.numeric >= (best?.numeric ?: 0)) {
                best = fields
                receivedAt = SystemClock.elapsedRealtime()
            }
        } catch (_: RuntimeException) {
            unreadable++
        }
    }

    @Synchronized fun result(): TreadMetricsResult {
        val count = if (callbacks == 1) "1 callback" else "$callbacks callbacks"
        val outcome = when {
            callbacks == 0 -> "No callbacks in 3 s · inconclusive"
            best != null -> "$count · map ${SystemClock.elapsedRealtime() - receivedAt} ms ago"
            else -> "$count · no tread map"
        }
        return TreadMetricsResult(outcome + if (unreadable > 0) " · $unreadable unreadable" else "", best)
    }
}

internal suspend fun observeTreadMetrics(service: IBinder): TreadMetricsResult {
    if (readBikeDescriptor(service) != WorkoutMetrics.ACTION) return TreadMetricsResult("Unexpected interface")
    val observation = TreadObservation()
    WorkoutMetrics.withCallback(service, MetricsCallback(observation::receive)) { delay(3_000) }
    return observation.result()
}

/** Only a deliberate report request on Aurora may subscribe. No workout or controller commands. */
internal suspend fun diagnoseTreadMetrics(context: Context): TreadMetricsResult {
    val platform = readPelotonPlatform(context)
    if (!isAuroraPlatform(platform) &&
        !(platform.isNullOrBlank() && org.afferfree.attachedMachine(context) == org.afferfree.Machine.AURORA)) {
        return TreadMetricsResult("Platform changed · skipped")
    }
    return try {
        if (!WorkoutMetrics.accessible(context)) return TreadMetricsResult("Service unavailable")
        withBikeService(context, WorkoutMetrics::intent, ::observeTreadMetrics)
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        TreadMetricsResult("Service timed out")
    } catch (e: CancellationException) {
        throw e
    } catch (_: SecurityException) {
        TreadMetricsResult("Access denied")
    } catch (e: Exception) {
        TreadMetricsResult("Service failed · ${e.javaClass.simpleName}")
    }
}
