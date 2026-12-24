package com.spop.poverlay.sensor.metrics

import android.content.Context
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import com.spop.poverlay.sensor.discovery.readBikeDescriptor
import com.spop.poverlay.sensor.interfaces.directMachine
import com.spop.poverlay.sensor.withBikeService
import com.spop.poverlay.util.readPelotonPlatform
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import org.afferfree.TreadMetrics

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

private class TreadObservation(private val stream: TreadMetrics.Stream? = null) {
    private var callbacks = 0
    private var unreadable = 0
    private var best: TreadFields? = null
    private var receivedAt = 0L

    private var sustained = false

    @Synchronized fun receive(data: Parcel): TreadMetrics? {
        callbacks++
        try {
            val received = SystemClock.elapsedRealtime()
            val event = data.metricsEvent()
            val sample = stream?.receive(event, received)
            // After the first complete live pair, keep only the count, labels and receipt time.
            if (sample != null) {
                if (sustained) {
                    receivedAt = received
                    return sample
                }
                sustained = true
            }
            val fields = treadFields(event) ?: return null
            if (fields.numeric >= (best?.numeric ?: 0)) {
                best = fields
                receivedAt = received
            }
            return sample
        } catch (_: RuntimeException) {
            unreadable++
            return null
        }
    }

    @Synchronized fun result(): TreadMetricsResult {
        val count = if (callbacks == 1) "1 callback" else "$callbacks callbacks"
        val outcome = when {
            callbacks == 0 -> if (stream == null) "No callbacks in 3 s · inconclusive" else "No callbacks yet"
            stream != null && !sustained && stream.last() != null ->
                "$count · snapshot only · waiting for repeated speed and incline"
            stream != null && !sustained && best?.numeric == 2 -> "$count · invalid values or units"
            best != null -> "$count · map ${SystemClock.elapsedRealtime() - receivedAt} ms ago"
            else -> "$count · no tread map"
        }
        return TreadMetricsResult(outcome + if (unreadable > 0) " · $unreadable unreadable" else "", best)
    }
}

/** One bounded live subscription. A report reads this observation without binding again. */
internal class LiveTreadMetrics(
    private val context: Context,
    private val accessible: () -> Boolean = { WorkoutMetrics.accessible(context) },
) {
    @Volatile private var observation: TreadObservation? = null
    fun report(): TreadMetricsResult? = observation?.result()
    fun clear() { observation = null }

    val readings = flow {
        clear()
        check(accessible()) { "MetricsService unavailable" }
        withBikeService(context, WorkoutMetrics::intent) { service ->
            check(readBikeDescriptor(service) == WorkoutMetrics.ACTION) { "Unexpected MetricsService interface" }
            val updates = Channel<TreadMetrics>(Channel.CONFLATED)
            val active = TreadObservation(TreadMetrics.Stream())
            observation = active
            val callback = MetricsCallback { data ->
                try {
                    active.receive(data)?.let { updates.trySend(it) }
                } catch (changed: IOException) {
                    updates.close(changed)
                }
            }
            val death = IBinder.DeathRecipient { updates.cancel() }
            service.linkToDeath(death, 0)
            try {
                WorkoutMetrics.withCallback(service, callback) {
                    while (currentCoroutineContext().isActive) {
                        val result = updates.receiveCatching()
                        val sample = result.getOrNull() ?: throw (result.exceptionOrNull() as? IOException
                            ?: IOException("MetricsService disconnected"))
                        emit(sample)
                    }
                }
            } finally {
                callback.detach()
                updates.cancel()
                runCatching { service.unlinkToDeath(death, 0) }
            }
        }
    }
}

internal suspend fun observeTreadMetrics(service: IBinder): TreadMetricsResult {
    if (readBikeDescriptor(service) != WorkoutMetrics.ACTION) return TreadMetricsResult("Unexpected interface")
    val observation = TreadObservation()
    WorkoutMetrics.withCallback(service, MetricsCallback { observation.receive(it) }) { delay(3_000) }
    return observation.result()
}

/** A short report-only subscription for Aurora when no live reader owns the route. */
internal suspend fun diagnoseTreadMetrics(context: Context): TreadMetricsResult {
    val platform = readPelotonPlatform(context)
    if (directMachine(platform) { org.afferfree.attachedMachine(context) } != org.afferfree.Machine.AURORA) {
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
