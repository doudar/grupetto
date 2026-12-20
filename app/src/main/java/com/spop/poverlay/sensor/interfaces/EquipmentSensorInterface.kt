package com.spop.poverlay.sensor.interfaces

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.spop.poverlay.calibration.GrupettoCalibrationManager
import com.spop.poverlay.control.BikeSample
import com.spop.poverlay.sensor.BikeServiceDiagnostics
import com.spop.poverlay.sensor.SensorSelection
import com.spop.poverlay.sensor.discovery.BikeProtocol
import com.spop.poverlay.sensor.discovery.BikeServiceEndpoint
import com.spop.poverlay.sensor.discovery.BikeServiceProfile
import com.spop.poverlay.sensor.discovery.firstBikeSample
import com.spop.poverlay.sensor.discovery.monitorBikeFrames
import com.spop.poverlay.sensor.power.PowerDisplay
import com.spop.poverlay.sensor.v1new.V1BikeService
import com.spop.poverlay.sensor.v1new.V1ServiceCandidate
import com.spop.poverlay.sensor.v1new.discoverV1BikeServices
import com.spop.poverlay.sensor.v1new.selectV1BikeServices
import com.spop.poverlay.sensor.withBikeService
import com.spop.poverlay.util.windowed
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.flow.*
import org.afferfree.AfferFreeService
import org.afferfree.EquipmentEvent
import org.afferfree.Machine
import org.afferfree.Reading
import org.afferfree.Waiting

internal enum class EquipmentProvider(val label: String) {
    Affernet("Affernet"), SensorData("SensorData"), Installed("Installed AfferFree"), BuiltIn("Built-in AfferFree");
    val afferFree get() = this == Installed || this == BuiltIn
}

internal data class EquipmentStatus(
    val message: String, val usbPermissionFor: Machine? = null, val connected: Boolean = false,
    val provider: EquipmentProvider? = null, val calibrationAvailable: Boolean = false,
    val profile: BikeServiceProfile? = null,
) {
    val needsBikePlusUsb get() = provider == EquipmentProvider.BuiltIn && usbPermissionFor == Machine.PLUS
}

/** One serial owner across settings, the overlay, recording and transmitters. Each attempt owns
 * its callbacks and binding until it returns. Losing the last subscriber cancels the whole chain. */
internal class EquipmentSensorInterface(
    private val context: Context,
    scope: CoroutineScope,
    private val machine: Machine,
    controlSupported: Boolean,
    private val native: SensorSelection? = null, // null when AfferFree is preferred
    private val discover: () -> List<V1ServiceCandidate> = {
        discoverV1BikeServices(context).filterNot { it.packageName == "${context.packageName}.test" }
    },
    private val installed: () -> Intent? = { installedAfferFree(context) },
    private val powerCalibration: GrupettoCalibrationManager? = null,
    private val onAfferFree: suspend (Boolean) -> Unit = {},
    private val onCalibrationLost: suspend () -> Unit = {},
) : LiveEquipment {
    override val deviceType = if (machine == Machine.TREAD || native == SensorSelection.Tread)
        DeviceType.Tread else DeviceType.Bike
    private val diagnostics = BikeServiceDiagnostics(context)
    private val idle = EquipmentStatus("Waiting for equipment")
    private val mutableStatus = MutableStateFlow(idle)
    val status = mutableStatus.asStateFlow()
    @Volatile private var local: AfferFreeService.LocalBinder? = null
    @Volatile private var writer: ((Int) -> Boolean)? = null
    override val bikeControl = if (controlSupported && (machine == Machine.PLUS || native == SensorSelection.BikePlus))
        configuredBikeControl(context) { writer?.invoke(it) == true } else null

    // Shared by the console and overlay. A denial must survive activity recreation, service
    // rebinds and reader retries. Only a rider action may ask again in this app process.
    private val usbRequested = AtomicBoolean()

    fun requestUsbAccess(automatic: Boolean = false) {
        val service = local ?: return
        val current = status.value
        if (current.usbPermissionFor == null || (automatic && !current.needsBikePlusUsb)) return
        if (usbRequested.getAndSet(true) && automatic) return
        service.requestAccess()
    }

    private val active = channelFlow<SensorInterface?> {
        val session = Session(this)
        try {
            session.connect()
            // Keep a terminal error visible until the last subscriber leaves.
            awaitCancellation()
        } finally {
            session.clear()
            mutableStatus.value = idle
            if (session.usingAfferFree) withContext(NonCancellable) { onAfferFree(false) }
        }
    }.flowOn(Dispatchers.IO).shareIn(scope,
        SharingStarted.WhileSubscribed(stopTimeoutMillis = 1_000, replayExpirationMillis = 0), replay = 1)

    // Capture can outlive settings and the overlay. Retain the shared reader without
    // collecting a second copy of its per-packet streams or opening another serial port.
    internal fun retainForCapture(scope: CoroutineScope) = active.launchIn(scope)

    private inner class Session(val output: ProducerScope<SensorInterface?>) {
        var usingAfferFree = false
        private var ticks: Job? = null
        private var capturedDiagnostics = false

        private fun reportFailure(reason: String) {
            if (native != SensorSelection.BikeV1 || capturedDiagnostics || usingAfferFree) {
                diagnostics.record(reason)
                return
            }
            // Capture at most one optional system snapshot per connection, off the handoff path.
            capturedDiagnostics = true
            output.launch { diagnostics.capture(reason) }
        }

        suspend fun connect() {
            when (native) {
                SensorSelection.BikeV1 -> {
                    val candidates = try {
                        val discovered = discover()
                        discovered.forEach {
                            diagnostics.record("Discovered ${it.protocol}: ${it.component} process=${it.processName} " +
                                "uid=${it.uid} permission=${it.permission ?: "none"} accessible=${it.accessible} system=${it.systemApp}")
                        }
                        selectV1BikeServices(discovered)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        reportFailure("Bike service discovery failed: ${e.message}")
                        emptyList()
                    }
                    if (candidates.isEmpty()) reportFailure("No accessible original Bike services")
                    for (candidate in candidates) {
                        val provider = if (candidate.protocol == V1BikeService.Affernet)
                            EquipmentProvider.Affernet else EquipmentProvider.SensorData
                        attempt(provider, candidate.component) {
                            withOriginalBike(context, candidate) { sensor ->
                                val endpoint = BikeServiceEndpoint(candidate.packageName, candidate.className, candidate.protocol.action)
                                val protocol = if (candidate.protocol == V1BikeService.Affernet)
                                    BikeProtocol.AffernetV1 else BikeProtocol.SensorData
                                monitor(provider, sensor, BikeServiceProfile(endpoint, protocol))
                            }
                        }
                    }
                }
                SensorSelection.BikePlus -> attempt(EquipmentProvider.Affernet) {
                    withBikePlus(context, { bikeControl?.acceptSample(it) }) { sensor, endpoint ->
                        monitor(EquipmentProvider.Affernet, sensor,
                            endpoint?.let { BikeServiceProfile(it, BikeProtocol.AffernetBikePlus) }, sensor::setResistance)
                    }
                }
                SensorSelection.Tread -> attempt(EquipmentProvider.Affernet) {
                    withTread(context) { monitor(EquipmentProvider.Affernet, it) }
                }
                else -> Unit
            }
            if (machine == Machine.NONE && native != null) {
                mutableStatus.value = EquipmentStatus("Native service unavailable. No supported AfferFree controller detected.")
                return
            }
            if (machine != Machine.NONE) {
                usingAfferFree = true
                onAfferFree(true)
                attempt(EquipmentProvider.Installed) {
                    val intent = installed() ?: return@attempt
                    stopAffernet()
                    withBikeService(context, { intent }) { binder ->
                        val client = InstalledAfferFree(machine, binder)
                        // An already running service can be in its 8-second serial retry backoff.
                        readDirect(EquipmentProvider.Installed, client.readings.timeout(10.seconds), client::setResistance)
                    }
                }
            }
            attempt(EquipmentProvider.BuiltIn) {
                if (machine != Machine.NONE) stopAffernet()
                withBikeService(context, {
                    Intent(context, AfferFreeService::class.java).putExtra("machine", machine.name)
                }) { binder ->
                    val service = binder as AfferFreeService.LocalBinder
                    local = service
                    try {
                        readDirect(EquipmentProvider.BuiltIn, service.events, service::setResistance)
                    } finally {
                        local = null
                    }
                }
            }
        }

        private suspend fun attempt(provider: EquipmentProvider, name: String = provider.label, run: suspend () -> Unit) {
            currentCoroutineContext().ensureActive()
            mutableStatus.value = EquipmentStatus("Connecting to ${provider.label}…", provider = provider)
            var failure: EquipmentStatus? = null
            try {
                run()
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is CancellationException && e !is TimeoutCancellationException) throw e
                val reason = if (e is TimeoutCancellationException) "telemetry timed out" else e.message ?: e.javaClass.simpleName
                reportFailure("$name unavailable: $reason")
                failure = EquipmentStatus("${provider.label} unavailable · $reason", provider = provider)
            } finally {
                clear()
            }
            failure?.let { mutableStatus.value = it }
        }

        private suspend fun monitor(provider: EquipmentProvider, sensor: SensorInterface,
            profile: BikeServiceProfile? = null, write: ((Int) -> Boolean)? = null) {
            firstBikeSample(sensor)
            val endpoint = profile?.endpoint
            val name = endpoint?.component ?: provider.label
            diagnostics.record("Telemetry verified from $name")
            select(provider, sensor, write, profile = profile, calibration = native == SensorSelection.BikeV1 &&
                endpoint?.packageName == "com.onepeloton.affernetservice" && provider == EquipmentProvider.Affernet)
            monitorBikeFrames(sensor)
        }

        private suspend fun readDirect(provider: EquipmentProvider, events: Flow<EquipmentEvent>,
            write: (Int) -> Boolean) {
            val sensor = AfferFreeSensorInterface(machine, share = provider == EquipmentProvider.BuiltIn)
            val originalBike = machine == Machine.BIKE
            events.collect { event ->
                when (event) {
                    is Waiting -> {
                        val lostConnection = mutableStatus.value.connected
                        clear()
                        mutableStatus.value = EquipmentStatus("${provider.label} · ${event.reason}",
                            usbPermissionFor = machine.takeIf { event.needsPermission }, provider = provider)
                        // If a restarted stock service interrupted the session, release it again
                        // once on disconnect. Don't repeatedly stop it on every failed poll.
                        if (lostConnection) stopAffernet()
                    }
                    is Reading -> {
                        val corrected = if (originalBike) powerCalibration?.afferFreePower(
                            event.receivedMs ?: SystemClock.elapsedRealtime(), event.watts.toDouble(),
                            event.rpm.toDouble(), event.resistance, event.adc) else null
                        sensor.publish(event, corrected)
                        if (!mutableStatus.value.connected) {
                            val source = if (event.sensorData) "SensorData" else "USB"
                            select(provider, sensor, write, " · $source", calibration = originalBike)
                        }
                        bikeControl?.acceptSample(BikeSample(event.watts, event.rpm, event.resistance,
                            SystemClock.elapsedRealtime()))
                    }
                }
            }
        }

        private suspend fun select(provider: EquipmentProvider, sensor: SensorInterface,
            write: ((Int) -> Boolean)?, detail: String = "", calibration: Boolean = false, profile: BikeServiceProfile? = null) {
            writer = write
            if (bikeControl != null) ticks = output.launch { bikeControl.runTicks() }
            mutableStatus.value = EquipmentStatus("${provider.label} connected$detail", connected = true,
                provider = provider, calibrationAvailable = calibration, profile = profile)
            output.send(sensor)
        }

        suspend fun clear() {
            writer = null
            ticks?.cancel()
            ticks = null
            bikeControl?.acceptSample(null)
            val previous = mutableStatus.value
            if (previous.connected) {
                mutableStatus.value = idle
                output.trySend(null)
                if (previous.calibrationAvailable && previous.provider?.afferFree == true) {
                    powerCalibration?.clearVerification()
                }
                if (previous.calibrationAvailable && output.isActive) onCalibrationLost()
            }
        }
    }

    /** Explicit stop is idempotent and never starts an absent service. Android can retain a
     * service bound by another client, so successful telemetry is still required after the stop. */
    private suspend fun stopAffernet() {
        val packageName = "com.onepeloton.affernetservice"
        val target = Intent().setClassName(packageName, "$packageName.AffernetService")
        try {
            if (!context.stopService(target)) return
            diagnostics.record("Requested Affernet stop for AfferFree")
            if (Build.VERSION.SDK_INT < 34) {
                // Allow onDestroy to return the UART before clearing the cached process.
                delay(300)
                val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                manager.killBackgroundProcesses(packageName)
            }
        } catch (e: SecurityException) {
            diagnostics.record("Android denied stopping Affernet: ${e.message}")
        }
    }

    // Clear stale output once on a disconnect. Reset the spike filter at every provider change.
    override val frames = active.equipmentFrames()
    override val power = active.flatMapLatest { it?.power ?: flowOf(0f) }
    override val nativePower = active.flatMapLatest { it?.nativePower ?: flowOf(0f) }
    override val displayPower = active.flatMapLatest { it?.displayPower ?: flowOf(PowerDisplay(0f)) }
    override val cadence = active.flatMapLatest { it?.cadence ?: flowOf(0f) }
    override val resistance = active.flatMapLatest {
        when {
            it == null -> flowOf(0f)
            it is AfferFreeSensorInterface || deviceType == DeviceType.Tread -> it.resistance
            else -> it.resistance.windowed(3, 1, true) { readings -> readings.min() }
        }
    }
    override val speed = if (deviceType == DeviceType.Tread)
        active.flatMapLatest { it?.speed ?: flowOf(0f) } else super.speed
    override val incline = if (deviceType == DeviceType.Tread)
        active.flatMapLatest { it?.incline ?: flowOf(0f) } else super.incline
}
