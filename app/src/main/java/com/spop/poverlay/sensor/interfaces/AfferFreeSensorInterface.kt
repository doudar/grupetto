package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.sensor.bindBikeService
import com.spop.poverlay.sensor.tread.inclinePercentFromRaw
import com.spop.poverlay.sensor.tread.mphFromRaw
import com.spop.poverlay.sensor.tread.treadPower
import com.spop.poverlay.util.isTreadPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import org.afferfree.AfferFreeService
import org.afferfree.Machine
import org.afferfree.Reading
import org.afferfree.Waiting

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

internal data class AfferFreeStatus(val message: String, val needsPermission: Boolean = false,
    val connected: Boolean = false)

internal class AfferFreeSensorInterface(
    context: Context,
    scope: CoroutineScope,
    machine: Machine,
    controlSupported: Boolean,
) : SensorInterface {
    override val deviceType = if (machine == Machine.TREAD) DeviceType.Tread else DeviceType.Bike
    private val searching = AfferFreeStatus("Looking for ${machine.label} via USB…")
    private val mutableStatus = MutableStateFlow(searching)
    val status = mutableStatus.asStateFlow()
    @Volatile private var connection: AfferFreeService.LocalBinder? = null
    override val bikeControl = if (machine == Machine.PLUS && controlSupported) {
        configuredBikeControl(context, true) { connection?.setResistance(it) == true }
    } else null

    fun requestUsbAccess() = checkNotNull(connection) { "USB service disconnected" }.requestAccess()

    // A single binding feeds settings, the overlay and all transmitters. Dropping the last
    // subscriber releases USB and invalidates the replay before the next ride.
    private val readings = flow {
        val binding = bindBikeService(context) {
            Intent(context, AfferFreeService::class.java).putExtra("machine", machine.name)
        }
        try {
            val local = binding.binder as AfferFreeService.LocalBinder
            connection = local
            coroutineScope {
                var ticks: Job? = null
                var connected = false
                local.events.collect { event ->
                    when (event) {
                        is Waiting -> {
                            mutableStatus.value = AfferFreeStatus(event.reason, event.needsPermission)
                            if (connected) {
                                connected = false
                                ticks?.cancel()
                                bikeControl?.acceptSample(null)
                                // Clear the last broadcast values once, without a fake idle heartbeat.
                                emit(Reading())
                            }
                        }
                        is Reading -> {
                            bikeControl?.acceptSample(BikeSample(event.watts, event.rpm,
                                event.resistance, SystemClock.elapsedRealtime()))
                            if (!connected) {
                                connected = true
                                mutableStatus.value = AfferFreeStatus("${machine.label} connected via USB", connected = true)
                                if (bikeControl != null) ticks = launch { bikeControl.runTicks() }
                            }
                            emit(event)
                        }
                    }
                }
            }
        } finally {
            mutableStatus.value = searching
            connection = null
            bikeControl?.acceptSample(null)
            binding.close()
        }
    }.catch { mutableStatus.value = AfferFreeStatus(it.message ?: "USB service unavailable") }
        .flowOn(Dispatchers.IO)
        .shareIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = 1_000, replayExpirationMillis = 0), replay = 1)

    override val power = if (deviceType == DeviceType.Tread) readings.map {
        treadPower(mphFromRaw(it.speedTenths), inclinePercentFromRaw(it.inclineTenths))
    } else readings.map { it.watts }
    override val cadence = readings.map { it.rpm }
    override val resistance = readings.map { it.resistance.toFloat() }
    override val speed = if (deviceType == DeviceType.Tread) readings.map { mphFromRaw(it.speedTenths) }
        else super.speed
    override val incline = if (deviceType == DeviceType.Tread) readings.map { inclinePercentFromRaw(it.inclineTenths) }
        else super.incline
}
