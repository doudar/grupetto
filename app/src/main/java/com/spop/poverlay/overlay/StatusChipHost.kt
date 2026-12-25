package com.spop.poverlay.overlay

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import com.spop.poverlay.Appearance
import com.spop.poverlay.ConfigurationRepository
import com.spop.poverlay.GrupettoApplication
import com.spop.poverlay.MainActivity
import com.spop.poverlay.OutboundTransportService
import com.spop.poverlay.ble.BleTransportStatus
import com.spop.poverlay.dircon.DirConStatus
import com.spop.poverlay.sensor.heartrate.HeartRateManager
import com.spop.poverlay.sensor.interfaces.DeviceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Process-level host for the single floating Grupetto status badge ("G").
 *
 * Owned by [GrupettoApplication] so transitioning between headless mode
 * ([OutboundTransportService]) and metrics overlay mode ([OverlayService]) keeps the exact same
 * Window attached on screen with zero teardown, zero re-attach, and zero blink. Closed only when
 * both services stop or the rider explicitly quits Grupetto.
 */
internal class StatusChipHost(
    private val app: GrupettoApplication,
) : LifecycleOwner, SavedStateRegistryOwner {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lifecycleRegistry = LifecycleRegistry(this)
    private var savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private var scope: CoroutineScope? = null
    private var configurationRepository: ConfigurationRepository? = null
    private var statusChipWindow: StatusChipWindow? = null
    private val canDrawOverlaysState = MutableStateFlow(false)
    private val hasBlePermissionsState = MutableStateFlow(false)
    private var appOpsManager: AppOpsManager? = null
    private var overlayOpListener: AppOpsManager.OnOpChangedListener? = null
    private var overlayRecheckJob: Job? = null
    private var started = false

    private val stopIfIdleRunnable = Runnable {
        if (!OutboundTransportService.isRunning.value && !OverlayService.isRunning.value) {
            stop()
        }
    }

    fun ensureStarted() {
        runOnMain {
            mainHandler.removeCallbacks(stopIfIdleRunnable)
            if (app.emulatedModel != null) return@runOnMain
            refreshPermissions()
            if (started) return@runOnMain

            lifecycleRegistry = LifecycleRegistry(this)
            savedStateController = SavedStateRegistryController.create(this).apply {
                performRestore(null)
            }
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

            val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            scope = hostScope
            started = true

            val repo = ConfigurationRepository(app.applicationContext, this, app.configurationPreferencesName)
            configurationRepository = repo
            registerOverlayPermissionWatcher()

            val chipWindow = StatusChipWindow(
                context = app.applicationContext,
                owner = this,
                savedStateOwner = this,
                initialCollapsed = repo.statusChipCollapsed.value,
                initialXFraction = repo.statusChipXFraction,
                initialYFraction = repo.statusChipYFraction,
                onCollapsedChanged = { collapsed -> repo.setStatusChipCollapsed(collapsed) },
                onPositionChanged = { xFraction, yFraction -> repo.setStatusChipPosition(xFraction, yFraction) },
                onOpenSettings = ::openSettingsActivity,
            )
            statusChipWindow = chipWindow

            val equipmentStatusFlow = app.equipment?.status ?: app.bikeServiceDiscovery.manualStatus
            val isTread = app.sensorInterface.deviceType == DeviceType.Tread
            val antSupported = app.antPlusServer.isSupported

            val hrChipState = combine(
                HeartRateManager.heartRate.map { it != null && it in 1..255 }.distinctUntilChanged(),
                HeartRateManager.connectedDevice,
                HeartRateManager.connectingDevice,
                HeartRateManager.savedDevices,
                combine(HeartRateManager.manuallyDisconnected, HeartRateManager.permissionRequired) { manual, perm ->
                    manual to perm
                },
            ) { hasLiveBpm, connected, connecting, saved, (manuallyDisconnected, permissionRequired) ->
                HrChipState(
                    hasLiveBpm = hasLiveBpm,
                    connected = connected != null,
                    connecting = connecting != null,
                    hasSavedDevices = saved.isNotEmpty(),
                    manuallyDisconnected = manuallyDisconnected,
                    permissionRequired = permissionRequired,
                )
            }.distinctUntilChanged()

            val transportChipState = combine(
                combine(repo.bleTxEnabled, hasBlePermissionsState, app.bleServer.transportStatus) { enabled, perms, status ->
                    Triple(enabled, perms, status)
                },
                repo.dirConEnabled,
                app.bleServer.dirConStatus,
                app.bleServer.dirConClientCount,
            ) { (bleEnabled, hasBlePerms, bleStatus), dirConEnabled, dirConStatus, dirConClients ->
                TransportChipState(
                    bleEnabled = bleEnabled,
                    hasBlePermissions = hasBlePerms,
                    bleStatus = bleStatus,
                    dirConEnabled = dirConEnabled,
                    dirConStatus = dirConStatus,
                    dirConClientCount = dirConClients,
                )
            }.distinctUntilChanged()

            val antChipState = combine(
                repo.antPlusTxEnabled,
                app.antPlusServer.status,
            ) { antEnabled, antStatus ->
                antEnabled to antStatus
            }.distinctUntilChanged()

            val visibilityState = combine(
                canDrawOverlaysState,
                OverlayService.reportVisible,
                repo.appearance,
            ) { canDraw, reportVisible, appearance ->
                ChipVisibilityState(
                    visible = canDraw && !reportVisible,
                    appearance = appearance,
                )
            }.distinctUntilChanged()

            hostScope.launch {
                combine(
                    equipmentStatusFlow,
                    transportChipState,
                    antChipState,
                    hrChipState,
                    visibilityState,
                ) { equipmentStatus, transport, (antEnabled, antStatus), hr, visibility ->
                    val snapshot = buildStatusChipSnapshot(
                        isTread = isTread,
                        equipmentStatus = equipmentStatus,
                        bleEnabled = transport.bleEnabled,
                        hasBlePermissions = transport.hasBlePermissions,
                        bleStatus = transport.bleStatus,
                        dirConEnabled = transport.dirConEnabled,
                        dirConStatus = transport.dirConStatus,
                        dirConClientCount = transport.dirConClientCount,
                        antSupported = antSupported,
                        antEnabled = antEnabled,
                        antStatus = antStatus,
                        hrBpm = null,
                        hrConnected = hr.connected || hr.hasLiveBpm,
                        hrConnecting = hr.connecting,
                        hrHasSavedDevices = hr.hasSavedDevices,
                        hrManuallyDisconnected = hr.manuallyDisconnected,
                        hrPermissionRequired = hr.permissionRequired,
                    )
                    ChipRenderState(
                        visible = visibility.visible,
                        snapshot = snapshot,
                        appearance = visibility.appearance,
                    )
                }.distinctUntilChanged().collect { render ->
                    chipWindow.update(
                        visible = render.visible,
                        newSnapshot = render.snapshot,
                        newAppearance = render.appearance,
                    )
                }
            }

            // Isolate per-beat BPM updates into their own lightweight state so 1 Hz heartbeats
            // never recompose the collapsed G badge or unrelated modules in the expanded chip.
            hostScope.launch {
                HeartRateManager.heartRate
                    .map { it?.takeIf { bpm -> bpm in 1..255 } }
                    .distinctUntilChanged()
                    .collect { bpm ->
                        chipWindow.updateLiveHeartRate(bpm)
                    }
            }
        }
    }

    fun refreshPermissions() {
        canDrawOverlaysState.value = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(app)
        hasBlePermissionsState.value = OutboundTransportService.hasOutboundBlePermissions(app)
    }

    fun refreshBounds() {
        runOnMain { statusChipWindow?.refreshBounds() }
    }

    /**
     * Defers teardown briefly across service handoffs ([OutboundTransportService] <-> [OverlayService])
     * so Show/Hide metrics never blinks the chip. Cancelled automatically when the next service calls [ensureStarted].
     */
    fun scheduleStopIfIdle() {
        runOnMain {
            mainHandler.removeCallbacks(stopIfIdleRunnable)
            mainHandler.postDelayed(stopIfIdleRunnable, ServiceHandoffGraceMs)
        }
    }

    fun stop() {
        runOnMain {
            mainHandler.removeCallbacks(stopIfIdleRunnable)
            if (!started) return@runOnMain
            started = false
            overlayRecheckJob?.cancel()
            overlayRecheckJob = null
            unregisterOverlayPermissionWatcher()
            statusChipWindow?.close()
            statusChipWindow = null
            configurationRepository = null
            scope?.cancel()
            scope = null
            // ON_STOP triggers ConfigurationRepository's own lifecycle observer to unregister cleanly.
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun registerOverlayPermissionWatcher() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val ops = app.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return
        val listener = AppOpsManager.OnOpChangedListener { op, pkg ->
            if (op == AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW && pkg == app.packageName) {
                // OnOpChangedListener fires on a binder thread; hop to main so started/scope/job stay serialized.
                runOnMain {
                    if (!started) return@runOnMain
                    refreshPermissions()
                    overlayRecheckJob?.cancel()
                    overlayRecheckJob = scope?.launch {
                        delay(300)
                        refreshPermissions()
                    }
                }
            }
        }
        runCatching {
            ops.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, app.packageName, listener)
            appOpsManager = ops
            overlayOpListener = listener
        }.onFailure { Timber.d(it, "AppOps overlay permission watcher unavailable") }
    }

    private fun unregisterOverlayPermissionWatcher() {
        val ops = appOpsManager
        val listener = overlayOpListener
        appOpsManager = null
        overlayOpListener = null
        if (ops != null && listener != null) {
            runCatching { ops.stopWatchingMode(listener) }
        }
    }

    private fun openSettingsActivity() {
        val intent = Intent(app, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        runCatching { app.startActivity(intent) }
            .onFailure { Timber.w(it, "Could not open MainActivity from status chip") }
    }

    private data class HrChipState(
        val hasLiveBpm: Boolean,
        val connected: Boolean,
        val connecting: Boolean,
        val hasSavedDevices: Boolean,
        val manuallyDisconnected: Boolean,
        val permissionRequired: Boolean,
    )

    private data class TransportChipState(
        val bleEnabled: Boolean,
        val hasBlePermissions: Boolean,
        val bleStatus: BleTransportStatus,
        val dirConEnabled: Boolean,
        val dirConStatus: DirConStatus,
        val dirConClientCount: Int,
    )

    private data class ChipVisibilityState(
        val visible: Boolean,
        val appearance: Appearance,
    )

    private data class ChipRenderState(
        val visible: Boolean,
        val snapshot: StatusChipSnapshot,
        val appearance: Appearance,
    )

    private companion object {
        private const val ServiceHandoffGraceMs = 450L
    }
}
