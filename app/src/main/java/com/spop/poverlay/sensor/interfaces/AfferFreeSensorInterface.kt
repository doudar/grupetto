package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import com.spop.poverlay.sensor.discovery.readBikeDescriptor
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
import org.afferfree.client.AfferFree
import org.afferfree.client.IAfferFree
import org.afferfree.client.IMetricsListener

/** A shared tablet model alone cannot distinguish a Bike+ from a Tread or Row. */
internal fun directMachine(platform: String?, attached: () -> Machine): Machine {
    val value = platform?.trim()?.lowercase()
    return when {
        value == "v1" -> Machine.BIKE
        value == "titan" -> Machine.PLUS
        isTreadPlatform(value) -> Machine.TREAD
        value.isNullOrEmpty() -> attached()
        else -> Machine.NONE
    }
}

/** Only the equipment API and the earlier USB-only API have the direct-reader contract. */
internal fun installedAfferFree(context: Context): Intent? =
    listOf(AfferFree.intent(), AfferFree.usbIntent()).firstOrNull {
        context.packageManager.resolveService(it, 0)?.serviceInfo?.exported == true
    }

internal fun equipmentReading(machine: Machine, sample: Bundle): Reading? {
    if (!AfferFree.isFresh(sample)) return null
    val source = sample.getString(AfferFree.SOURCE)
    val sensorData = source == AfferFree.SENSOR_DATA
    if (source != AfferFree.USB && !(sensorData && machine == Machine.BIKE)) return null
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
    return Reading(watts.toFloat(), rpm.toFloat(), level, sensorData = sensorData,
        adc = sample.getInt(AfferFree.ADC, -1).takeIf { it in 1..9999 },
        receivedMs = sample.getLong(AfferFree.RECEIVED_MS))
}

/** One subscription. Drop stale, repeated or mismatched callbacks before they can keep a ride alive. */
internal class InstalledAfferFree(private val machine: Machine, private val binder: IBinder) {
    private val service = IAfferFree.Stub.asInterface(binder)
    @Volatile private var received = -1L

    private val packets = callbackFlow<Bundle> {
        check(readBikeDescriptor(binder) == IAfferFree.DESCRIPTOR) { "Unexpected AfferFree interface" }
        val listener = object : IMetricsListener.Stub() {
            override fun onMetrics(sample: Bundle?) { if (sample != null) trySend(sample) }
            override fun onDisconnected() { close(IOException("AfferFree disconnected")) }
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
    val readings = packets.mapNotNull { sample ->
        val sequence = sample.getLong(AfferFree.SEQUENCE, -1)
        if (sequence <= lastSequence) return@mapNotNull null
        equipmentReading(machine, sample)?.also {
            lastSequence = sequence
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
                bikeFrame(if (sample.sensorData) AfferFree.SENSOR_DATA else AfferFree.USB,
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
