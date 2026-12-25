package com.spop.poverlay.sensor.afferfree

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.spop.poverlay.GrupettoApplication
import com.spop.poverlay.sensor.interfaces.installedAfferFree
import com.spop.poverlay.sensor.power.freshExternalPower
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.afferfree.client.AfferFree
import org.afferfree.client.IAfferFree

/** Public, bound-only facade. The private hardware service never accepts an external Intent. */
class AfferFreeProviderService : Service() {
    private val app get() = application as GrupettoApplication
    // Serialize Binder notifications, including disconnects, away from the UI and sensor callbacks.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val bound = mutableSetOf<String>()
    private val streaming = MutableStateFlow(false)
    private val endpoints by lazy {
        listOf(AfferFree.ACTION_EQUIPMENT, AfferFree.ACTION_USB, IAfferFree.DESCRIPTOR).associateWith { action ->
            AfferFreeApi(this, action != AfferFree.ACTION_EQUIPMENT, app.afferFreeTrainer, scope) {
                when {
                    app.liveEquipment == null -> "No supported equipment selected"
                    app.equipment == null -> app.bikeServiceDiscovery.connection.value
                    else -> app.equipment?.status?.value?.takeUnless { it.connected }?.message
                        ?: "Waiting for equipment readings"
                }
            }
        }
    }
    private val packages = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.data?.schemeSpecificPart != "org.afferfree") return
            if (intent.action == Intent.ACTION_PACKAGE_REMOVED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            refresh()
        }
    }

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addDataScheme("package")
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
        }
        ContextCompat.registerReceiver(this, packages, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            var sequence = 0L
            streaming.collectLatest { enabled ->
                if (enabled) app.liveEquipment?.frames?.collect { frame ->
                    if (frame != null) {
                        frame.putLong(AfferFree.SEQUENCE, ++sequence)
                        if (frame.containsKey(AfferFree.WATTS)) {
                            freshExternalPower(app.powerMeterManager.reading.value, SystemClock.elapsedRealtime())
                                ?.let { frame.putDouble(AfferFree.WATTS, it.toDouble()) }
                        }
                    }
                    endpoints.values.forEach { it.publish(frame) }
                }
            }
        }
    }

    // Android caches the first Binder for each action. Recheck on package changes as well
    // as on bind, so installing standalone during a ride immediately revokes old handles.
    // Yield whenever standalone is installed, even if Android has not yet granted Grupetto
    // org.afferfree.permission.BIKE (install-order trap): standalone still owns the provider role.
    private fun refresh(): Boolean {
        val available = installedAfferFree(this) == null
        endpoints.forEach { (action, api) ->
            if (available && action in bound) api.enable() else api.disable()
        }
        streaming.value = available && bound.isNotEmpty()
        return available
    }

    override fun onBind(intent: Intent): IBinder? {
        val action = intent.action ?: return null
        val api = endpoints[action] ?: return null
        bound.add(action)
        if (!refresh()) {
            bound.remove(action)
            return null
        }
        return api
    }

    override fun onUnbind(intent: Intent): Boolean {
        bound.remove(intent.action)
        refresh()
        return true
    }

    override fun onRebind(intent: Intent) {
        intent.action?.takeIf { it in endpoints }?.let { bound.add(it) }
        refresh()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(packages)
        scope.cancel()
        endpoints.values.forEach { it.disable() }
        super.onDestroy()
    }
}
