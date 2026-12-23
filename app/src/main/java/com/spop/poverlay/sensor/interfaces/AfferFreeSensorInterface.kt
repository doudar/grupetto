package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.spop.poverlay.sensor.power.DisplayPowerSource
import com.spop.poverlay.sensor.power.PowerDisplay
import com.spop.poverlay.sensor.tread.inclinePercentFromRaw
import com.spop.poverlay.sensor.tread.mphFromRaw
import com.spop.poverlay.sensor.tread.treadPower
import com.spop.poverlay.util.isTreadPlatform
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import org.afferfree.Machine
import org.afferfree.Reading
import org.afferfree.Waiting
import org.afferfree.client.AfferFree
import org.afferfree.client.IAfferFree
import org.afferfree.client.IMetricsListener

/** A shared tablet model alone cannot distinguish a Bike+ from a Tread or Row. */
internal fun directMachine(platform: String?, attached: () -> Machine?): Machine? {
    val value = platform?.trim()?.lowercase()
    return when {
        value == "v1" -> Machine.BIKE
        value == "titan" -> Machine.PLUS
        isTreadPlatform(value) -> Machine.TREAD
        value.isNullOrEmpty() -> attached()
        else -> Machine.NONE
    }
}

internal const val AFFERFREE_BIKE_PERMISSION = "org.afferfree.permission.BIKE"

internal data class AfferFreeEndpoint(
    val intent: Intent,
    val managesAffernet: Boolean = false,
    val permissionGranted: Boolean = true,
)

internal data class ResolvedAfferFreeService(
    val exported: Boolean,
    val managesAffernet: Boolean,
    val permission: String?,
)

/**
 * Newer standalone readers own the passive binding. A second owner would block their stop fallback.
 * Requires `<queries><package android:name="org.afferfree" /></queries>` in the manifest on API 30+.
 */
internal fun installedAfferFree(context: Context): AfferFreeEndpoint? =
    resolveInstalledAfferFree(
        candidates = listOf(AfferFree.intent(), AfferFree.usbIntent()),
        resolveService = { intent ->
            context.packageManager.resolveService(intent, PackageManager.GET_META_DATA)?.serviceInfo?.let { info ->
                ResolvedAfferFreeService(
                    exported = info.exported,
                    managesAffernet = info.metaData?.getBoolean("org.afferfree.MANAGES_AFFERNET") == true,
                    permission = info.permission,
                )
            }
        },
        isPermissionGranted = { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        },
    )

internal fun resolveInstalledAfferFree(
    candidates: List<Intent>,
    resolveService: (Intent) -> ResolvedAfferFreeService?,
    isPermissionGranted: (String) -> Boolean,
): AfferFreeEndpoint? =
    candidates.firstNotNullOfOrNull { intent ->
        val service = resolveService(intent)
        if (service?.exported != true) null else {
            val requiredPermission = service.permission?.takeIf { it.isNotBlank() }
            AfferFreeEndpoint(
                intent = intent,
                managesAffernet = service.managesAffernet,
                // If an older standalone build exports its service without a permission requirement,
                // do not falsely treat it as denied.
                permissionGranted = requiredPermission == null || isPermissionGranted(requiredPermission),
            )
        }
    }

internal fun equipmentReading(machine: Machine, sample: Bundle): Reading? {
    if (!AfferFree.isFresh(sample)) return null
    val source = sample.getString(AfferFree.SOURCE) ?: return null
    if (source != AfferFree.USB && (machine != Machine.BIKE ||
            (source != AfferFree.SENSOR_DATA && source != AfferFree.METRICS_SERVICE))) return null
    val reported = sample.getString(AfferFree.MACHINE)
    if (machine == Machine.TREAD && reported == AfferFree.TREAD) {
        val mph = sample.getDouble(AfferFree.SPEED_MPH, Double.NaN)
        val grade = sample.getDouble(AfferFree.GRADE_PERCENT, Double.NaN)
        if (mph !in 0.0..25.5 || grade !in 0.0..25.5) return null
        return Reading(speedTenths = (mph * 10).roundToInt(), inclineTenths = (grade * 10).roundToInt())
    }
    val plus = machine == Machine.PLUS && reported == AfferFree.BIKE_PLUS
    if (!plus && !(machine == Machine.BIKE && reported == AfferFree.BIKE)) return null
    val watts = sample.getDouble(AfferFree.WATTS, Double.NaN)
    val rpm = sample.getInt(AfferFree.RPM, -1)
    val actual = sample.getInt(AfferFree.RESISTANCE, -1)
    val level = if (plus) sample.getInt(AfferFree.TARGET_RESISTANCE, -1) else actual
    if (actual !in 0..100 || level !in 0..100 || watts !in 0.0..2500.0 || rpm !in 0..250) return null
    if (!plus && (watts > 2000.0 || rpm > 199)) return null
    if (plus) return Reading(watts.toFloat(), rpm.toFloat(), level)
    // Keep the original sample time for pairing with pedals, including time spent in Binder's queue.
    return Reading(watts.toFloat(), rpm.toFloat(), level, source = source,
        adc = sample.getInt(AfferFree.ADC, -1).takeIf { source != AfferFree.METRICS_SERVICE && it in 1..9999 },
        receivedMs = sample.getLong(AfferFree.RECEIVED_MS))
}

/** One subscription. Drop stale, repeated or mismatched callbacks before they can keep a ride alive. */
internal class InstalledAfferFree(
    private val machine: Machine, private val binder: IBinder, private val managesAffernet: Boolean = false,
) {
    private val service = IAfferFree.Stub.asInterface(binder)
    @Volatile private var received = -1L

    private val packets = callbackFlow<Bundle?> {
        val listener = object : IMetricsListener.Stub() {
            override fun onMetrics(sample: Bundle?) { if (sample != null) trySend(sample) }
            override fun onDisconnected() {
                if (machine == Machine.BIKE) trySend(null) else close(IOException("AfferFree disconnected"))
            }
        }
        val death = IBinder.DeathRecipient { close(IOException("AfferFree stopped")) }
        binder.linkToDeath(death, 0)
        try {
            service.subscribe(listener)
            awaitClose()
        } finally {
            received = -1L
            runCatching { service.unsubscribe(listener) }
            runCatching { binder.unlinkToDeath(death, 0) }
        }
    }.buffer(32, BufferOverflow.DROP_OLDEST)

    private var lastSequence = -1L
    private var lastWasInternal = false
    val events = packets.mapNotNull { sample ->
        if (sample == null) {
            // Standalone 0.3.0 retries SensorData on this subscription even without
            // MANAGES_AFFERNET. Starting another reader would race it for the same port.
            // Decide in callback order, after validating the preceding measurement.
            if (!managesAffernet && !lastWasInternal) throw IOException("AfferFree disconnected")
            // Repeated offline notices must not extend the no-reading deadline.
            if (received < 0) return@mapNotNull null
            received = -1L
            return@mapNotNull Waiting("Waiting for Bike readings")
        }
        val sequence = sample.getLong(AfferFree.SEQUENCE, -1)
        if (sequence <= lastSequence) return@mapNotNull null
        equipmentReading(machine, sample)?.also {
            lastSequence = sequence
            lastWasInternal = it.source != AfferFree.USB
            received = sample.getLong(AfferFree.RECEIVED_MS)
        }
    }

    fun setResistance(level: Int): Boolean {
        val latest = received
        if (machine != Machine.PLUS || level !in 0..100 || latest < 0 ||
            SystemClock.elapsedRealtime() - latest !in 0..AfferFree.MAX_AGE_MS) return false
        return runCatching { service.setResistance(level) }.isSuccess
    }
}

/** Both AfferFree implementations already supply complete, coherent measurements. */
internal class AfferFreeSensorInterface(private val machine: Machine, private val share: Boolean) : EquipmentReader() {
    override val deviceType = if (machine == Machine.TREAD) DeviceType.Tread else DeviceType.Bike
    private val readings = MutableSharedFlow<Reading>(replay = 1, extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val originalBikePower = if (machine == Machine.BIKE) MutableSharedFlow<PowerDisplay>(
        replay = 1, extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST) else null

    fun publish(sample: Reading, corrected: Float? = null) {
        readings.tryEmit(sample)
        val watts = if (machine == Machine.BIKE && corrected != null) corrected else sample.watts
        originalBikePower?.tryEmit(PowerDisplay(watts,
            if (corrected != null) DisplayPowerSource.Corrected else DisplayPowerSource.Bike, sample.watts))
        // Never relay a standalone service back out to another client.
        if (!share) return
        publishFrame {
            val tread = sample.tread
            if (tread != null) {
                treadFrame(AfferFree.USB, tread.speed, tread.incline, tread.targetSpeed, tread.targetIncline,
                    tread.maxSpeed, tread.maxIncline, tread.rpm, tread.key, tread.person)
            } else {
                bikeFrame(sample.source,
                    watts, sample.rpm.roundToInt(), sample.actualResistance,
                    sample.resistance.takeIf { machine == Machine.PLUS }, sample.motorPosition,
                    sample.targetWatts, sample.adc)
            }
        }
    }

    override val nativePower = if (deviceType == DeviceType.Tread) readings.map {
        treadPower(mphFromRaw(it.speedTenths), inclinePercentFromRaw(it.inclineTenths))
    } else readings.map { it.watts }
    override val power = originalBikePower?.map { it.watts } ?: nativePower
    override val displayPower = originalBikePower ?: super.displayPower
    override val cadence = readings.map { it.rpm }
    override val resistance = readings.map { it.resistance.toFloat() }
    override val speed = if (deviceType == DeviceType.Tread) readings.map { mphFromRaw(it.speedTenths) }
        else super.speed
    override val incline = if (deviceType == DeviceType.Tread) readings.map { inclinePercentFromRaw(it.inclineTenths) }
        else super.incline
}
