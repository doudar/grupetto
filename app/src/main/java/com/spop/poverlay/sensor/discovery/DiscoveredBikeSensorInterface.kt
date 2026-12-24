package com.spop.poverlay.sensor.discovery

import android.content.Context
import com.spop.poverlay.sensor.callbackClient
import android.os.IBinder
import com.spop.poverlay.sensor.withBikeService
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import com.spop.poverlay.sensor.interfaces.SensorInterface
import com.spop.poverlay.sensor.interfaces.LiveEquipment
import com.spop.poverlay.sensor.interfaces.equipmentFrames
import com.spop.poverlay.sensor.v1legacy.SensorDataSensor
import com.spop.poverlay.sensor.v1new.V1NewCombinedSensor
import com.spop.poverlay.sensor.v2.BikePlusCombinedSensor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration.Companion.seconds

// A remote descriptor query can hang in native Binder, which coroutine cancellation cannot interrupt.
// One worker and one queued request bound this failure across repeated scans. The queue also avoids
// rejecting the next query during the tiny interval between resuming a caller and returning the worker.
private val descriptorWorker = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(1)) { runnable ->
    Thread(runnable, "BikeInterfaceDescriptor").apply { isDaemon = true }
}

internal suspend fun readBikeDescriptor(binder: IBinder): String? = withTimeout(1_500) {
    suspendCancellableCoroutine { continuation ->
        val task = Runnable {
            try { continuation.resume(binder.interfaceDescriptor) }
            catch (e: Exception) { continuation.resumeWithException(e) }
        }
        continuation.invokeOnCancellation { descriptorWorker.remove(task) }
        try {
            descriptorWorker.execute(task)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            continuation.resumeWithException(IllegalStateException("An earlier descriptor query is still blocked"))
        }
    }
}

internal suspend fun <T> withBikeBinding(context: Context, endpoint: BikeServiceEndpoint,
    block: suspend (IBinder) -> T): T = withBikeService(context, endpoint::intent, block)

/** Only telemetry adapters are available here. Discovered services never enable motor/calibration writes. */
internal suspend fun <T> withKnownBikeTelemetry(binder: IBinder, protocol: BikeProtocol,
    clientName: String?, block: suspend (SensorInterface) -> T): T = coroutineScope {
    when (protocol) {
        BikeProtocol.AffernetV1 -> {
            val sensor = V1NewCombinedSensor(binder, clientName)
            try { sensor.start(); block(sensor) } finally { sensor.stop() }
        }
        BikeProtocol.AffernetBikePlus -> {
            val sensor = BikePlusCombinedSensor(binder)
            try { sensor.start(); block(sensor) } finally { sensor.stop() }
        }
        BikeProtocol.SensorData -> {
            val sensor = SensorDataSensor(binder)
            val polling = launch { sensor.run() }
            try { block(sensor) } finally {
                polling.cancel()
                try { withContext(NonCancellable) { polling.join() } } finally { sensor.close() }
            }
        }
    }
}

internal suspend fun firstBikeSample(
    sensor: SensorInterface, power: Flow<Float> = sensor.power,
): BikeTelemetrySample = withTimeout(5_000) {
    combine(power, sensor.cadence, sensor.resistance, ::BikeTelemetrySample).first { it.plausible() }
}

// Each adapter emits power once per complete frame, including identical idle readings.
internal suspend fun monitorBikeFrames(sensor: SensorInterface) = sensor.power.timeout(6.seconds).collect()

/** Restores the explicitly selected endpoint on every launch, including on an unrecognized tablet. */
class DiscoveredBikeSensorInterface internal constructor(
    private val context: Context,
    private val profile: BikeServiceProfile,
    private val status: (EquipmentStatus) -> Unit,
) : LiveEquipment {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    fun stop() = scope.cancel()
    private val sensor = flow<SensorInterface?> {
        var verified = false
        try {
            status(EquipmentStatus("Connecting to ${profile.protocol.label}…"))
            if (profile.protocol == BikeProtocol.SensorData) {
                check(!shouldSkipSensorData(profile.endpoint, collectBikeServiceInventory(context).services)) {
                    "Affernet may be using the sensor connection. Reopen Diagnostics to check."
                }
            }
            withBikeBinding(context, profile.endpoint) { binder ->
                val descriptor = readBikeDescriptor(binder)
                check(BikeProtocol.identify(descriptor, profile.endpoint.action) == profile.protocol) {
                    "Service interface changed. Reopen Diagnostics to check. Received $descriptor"
                }
                withKnownBikeTelemetry(binder, profile.protocol,
                    context.callbackClient(profile.endpoint.packageName, "Grupetto")) { connected ->
                    firstBikeSample(connected)
                    status(EquipmentStatus("${profile.protocol.label} connected", connected = true, profile = profile))
                    emit(connected)
                    verified = true
                    monitorBikeFrames(connected)
                }
            }
        } catch (e: TimeoutCancellationException) {
            status(EquipmentStatus("No bike readings. Choose another service or use automatic selection."))
        } catch (e: CancellationException) {
            status(EquipmentStatus("Waiting for bike readings"))
            throw e
        } catch (e: Exception) {
            status(EquipmentStatus("Selected service unavailable: ${e.message ?: e.javaClass.simpleName}"))
        }
        if (verified) emit(null)
    }.shareIn(scope, SharingStarted.WhileSubscribed(1_000, replayExpirationMillis = 0), 1)
    override val frames = sensor.equipmentFrames()
    override val power = sensor.flatMapLatest { it?.power ?: flowOf(0f) }
    override val cadence = sensor.flatMapLatest { it?.cadence ?: flowOf(0f) }
    override val resistance = sensor.flatMapLatest { it?.resistance ?: flowOf(0f) }
}
