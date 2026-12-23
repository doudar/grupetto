package com.spop.poverlay.sensor.discovery

import android.content.Context
import com.spop.poverlay.sensor.callbackClient
import android.net.Uri
import com.spop.poverlay.sensor.bikeConnectionHistory
import com.spop.poverlay.sensor.interfaces.EquipmentStatus
import com.spop.poverlay.sensor.interfaces.SensorInterface
import com.spop.poverlay.util.readPelotonPlatform
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.afferfree.Machine

data class BikeDiscoveryState(
    val scanning: Boolean = false,
    val message: String = "",
    val serviceCount: Int = 0,
    val results: List<BikeProbeResult> = emptyList(),
    val notes: List<String> = emptyList(),
    val reportAvailable: Boolean = false,
    val saved: BikeServiceProfile? = null,
    val useAfferFree: Boolean = false,
) {
    val selected get() = if (useAfferFree) null else saved
}

/** The latest scan and its report survive leaving Diagnostics. */
class BikeServiceDiscovery internal constructor(
    private val context: Context,
    private val inventoryProvider: suspend () -> BikeServiceInventory = { collectBikeServiceInventory(context) },
    private val controller: Machine? = null,
    private val probe: suspend (BikeServiceEndpoint) -> BikeProbeResult = { probeBikeEndpoint(context, it) },
) {
    private val store = BikeDiscoveryStore(context)
    // One source per process. The settings screen restarts Grupetto after a successful commit.
    val useAfferFree = store.useAfferFree
    fun setAfferFree(enabled: Boolean) = !state.value.scanning && store.setAfferFree(enabled)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var scanJob: Job? = null
    @Volatile private var scanInventory: CompletableDeferred<BikeServiceInventory?>? = null
    private val mutableState = MutableStateFlow(BikeDiscoveryState(
        reportAvailable = store.reportFile.isFile,
        saved = store.selected()?.takeUnless {
            it.endpoint.packageName == "org.afferfree" || knownNonBikePlatform(readPelotonPlatform(context), controller)
        },
        useAfferFree = useAfferFree))
    val state = mutableState.asStateFlow()
    private val mutableStatus = MutableStateFlow<EquipmentStatus?>(null)
    internal val manualStatus = mutableStatus.asStateFlow()
    // Keep the text status available to service clients without collecting the bike stream again.
    private val mutableConnection = MutableStateFlow("Using automatic device selection")
    val connection = mutableConnection.asStateFlow()
    internal fun connectionStatus(status: EquipmentStatus) {
        if (!status.message.startsWith("Connecting to ")) {
            state.value.selected?.let { bikeConnectionHistory.selectedService(it.protocol, status.connected, status.message) }
        }
        mutableStatus.value = status
        mutableConnection.value = status.message
    }

    fun selectedProfile() = state.value.selected?.takeUnless {
        knownNonBikePlatform(readPelotonPlatform(context), controller)
    }

    // A probe can start the service that just released the serial port. Finish unbinding
    // before SensorData or either AfferFree reader takes over, even in automatic mode.
    internal var scansPaused = false
        private set
    internal suspend fun pauseScans(active: Boolean) = withContext(Dispatchers.Main.immediate) {
        scansPaused = active
        if (active) scanJob?.cancelAndJoin()
    }

    // Set the flag on the UI thread before launching so repeated visits cannot overlap.
    internal fun scan(sensor: SensorInterface? = null, status: StateFlow<EquipmentStatus?> = manualStatus) {
        if (useAfferFree || scansPaused || mutableState.value.scanning) return
        if (status.value?.controller != null || knownNonBikePlatform(readPelotonPlatform(context), controller)) return
        mutableState.value = mutableState.value.copy(scanning = true, message = "Reading installed services…",
            serviceCount = 0, results = emptyList(), notes = emptyList())
        val snapshot = CompletableDeferred<BikeServiceInventory?>()
        scanInventory = snapshot
        scanJob = scope.launch(start = CoroutineStart.ATOMIC) { runScan(sensor, status, snapshot) }
    }
    fun cancel() { scanJob?.cancel() }

    // Reports can await a scan's passive read. A scan never waits for a report, even when
    // SensorData takes over mid-scan and the report has to read its own inventory.
    internal suspend fun passiveInventory() = scanInventory?.await() ?: inventoryProvider()

    /** Only reuse a matching live binding. A different action can expose a different interface. */
    private suspend fun activeReading(
        endpoint: BikeServiceEndpoint, sensor: SensorInterface?, status: StateFlow<EquipmentStatus?>,
    ): BikeProbeResult? {
        val active = status.value ?: return null
        val profile = active.profile ?: return null
        if (!active.connected || sensor == null || !endpoint.sameBindingAs(profile.endpoint)) return null
        // Read bike watts even when an external meter supplies display watts.
        val sample = try {
            firstBikeSample(sensor, sensor.nativePower)
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            null
        }
        return if (sample != null && status.value === active)
            BikeProbeResult(endpoint, profile.protocol.descriptor, profile.protocol, sample, "Verified using the active connection")
        else BikeProbeResult(endpoint, outcome = "Active connection changed or stopped responding")
    }

    private suspend fun runScan(sensor: SensorInterface?, status: StateFlow<EquipmentStatus?>,
        snapshot: CompletableDeferred<BikeServiceInventory?>) {
        var inventory = BikeServiceInventory(emptyList(), emptyList())
        val results = mutableListOf<BikeProbeResult>()
        var message = "Discovery complete"
        try {
            inventory = inventoryProvider()
            snapshot.complete(inventory)
            mutableState.value = mutableState.value.copy(serviceCount = inventory.services.size, notes = inventory.notes)
            // Save the passive inventory first, so even an interrupted Binder probe leaves useful evidence.
            store.saveReport(inventory, results, "Inventory complete; probing interfaces")
            val endpoints = probeEndpoints(inventory.services)
            if (endpoints.size > 24) inventory = inventory.copy(notes = inventory.notes +
                "Only the first 24 candidate endpoints were probed; all inventoried services are included in this report.")
            withTimeout(45_000) {
                for ((index, endpoint) in endpoints.take(24).withIndex()) {
                    ensureActive()
                    mutableState.value = mutableState.value.copy(message = "Checking service ${index + 1} of ${minOf(endpoints.size, 24)}…")
                    val skip = shouldSkipSensorData(endpoint, inventory.services) ||
                        (endpoint.action == BikeProtocol.SensorData.action && results.any {
                            it.protocol == BikeProtocol.AffernetV1 || it.protocol == BikeProtocol.AffernetBikePlus
                        })
                    results += activeReading(endpoint, sensor, status) ?: if (skip) BikeProbeResult(endpoint,
                        outcome = "Skipped: an enabled Affernet provider may own the sensor connection")
                    else probe(endpoint)
                    mutableState.value = mutableState.value.copy(results = results.toList())
                    store.saveReport(inventory, results, "Probing interfaces")
                }
            }
            val verified = results.count { it.profile != null }
            bikeConnectionHistory.scanComplete(verified, results.size)
            message = when (verified) {
                0 -> "No compatible services found. Check the bike connection and reopen Diagnostics."
                1 -> "1 compatible service found"
                else -> "$verified compatible services found"
            }
        } catch (e: TimeoutCancellationException) {
            message = "Scan timed out. Reopen Diagnostics to try again."
        } catch (e: CancellationException) {
            message = "Scan cancelled. Reopen Diagnostics to try again."
        } catch (e: Exception) {
            message = "Scan failed. ${e.message ?: e.javaClass.simpleName}"
        } finally {
            snapshot.complete(null)
            scanInventory = null
            withContext(NonCancellable + Dispatchers.IO) {
                try { store.saveReport(inventory, results, message) }
                catch (e: Exception) { message += " Report could not be saved: ${e.javaClass.simpleName}" }
                mutableState.value = mutableState.value.copy(scanning = false, message = message,
                    results = results.toList(), serviceCount = inventory.services.size, notes = inventory.notes,
                    reportAvailable = store.reportFile.isFile)
            }
        }
    }

    /** Only a successfully read endpoint from this scan can replace automatic selection. */
    fun select(result: BikeProbeResult): Boolean {
        if (useAfferFree || state.value.scanning || result !in state.value.results) return false
        if (knownNonBikePlatform(readPelotonPlatform(context), controller)) return false
        val profile = result.profile ?: return false
        if (!store.select(profile)) return false
        mutableState.value = state.value.copy(saved = profile)
        return true
    }
    fun useAutomatic(): Boolean {
        if (state.value.scanning || !store.select(null)) return false
        mutableState.value = state.value.copy(saved = null)
        return true
    }
    suspend fun exportReport(uri: Uri) = withContext(Dispatchers.IO) {
        store.reportFile.inputStream().use { input ->
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "Cannot open report destination" }
                .use { output -> input.copyTo(output) }
        }
    }
}

internal suspend fun probeBikeEndpoint(context: Context, endpoint: BikeServiceEndpoint): BikeProbeResult {
    var descriptor: String? = null
    var protocol: BikeProtocol? = null
    return try {
        withBikeBinding(context, endpoint) { binder ->
            descriptor = readBikeDescriptor(binder)
            protocol = BikeProtocol.identify(descriptor, endpoint.action)
            val known = protocol
            if (known == null) BikeProbeResult(endpoint, descriptor, outcome = "Unknown interface; no telemetry commands sent")
            else if (knownNonBikePlatform(readPelotonPlatform(context)))
                BikeProbeResult(endpoint, descriptor, known, outcome = "Bike interface exposed on a non-bike platform; telemetry not requested")
            else withKnownBikeTelemetry(binder, known,
                context.callbackClient(endpoint.packageName, "GrupettoDiscovery-${java.util.UUID.randomUUID()}")) { sensor ->
                BikeProbeResult(endpoint, descriptor, known, firstBikeSample(sensor), "Bike telemetry verified")
            }
        }
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        BikeProbeResult(endpoint, descriptor, protocol, outcome = "Connection or telemetry timed out")
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        BikeProbeResult(endpoint, descriptor, protocol, outcome = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(200)}")
    }
}
