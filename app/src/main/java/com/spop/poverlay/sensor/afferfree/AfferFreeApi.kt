package com.spop.poverlay.sensor.afferfree

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteCallbackList
import android.os.RemoteException
import com.spop.poverlay.control.AfferFreeClient
import com.spop.poverlay.control.BikeControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.afferfree.client.AfferFree.*
import org.afferfree.client.IAfferFree
import org.afferfree.client.IMetricsListener

/** One binding action. Android can cache this Binder across clients and service rebinds. */
internal class AfferFreeApi(
    private val context: Context,
    private val usbOnly: Boolean,
    private val control: BikeControl?,
    private val delivery: CoroutineScope,
    private val status: () -> String,
) : IAfferFree.Stub() {
    private inner class Subscribers : RemoteCallbackList<IMetricsListener>() {
        val clients = mutableMapOf<IBinder, AfferFreeClient>()

        override fun onCallbackDied(callback: IMetricsListener) {
            synchronized(this@AfferFreeApi) { forget(callback.asBinder()) }
        }

        fun forget(key: IBinder) {
            clients.remove(key)?.let { control?.disconnectAfferFree(it) }
        }

        fun disarm() = clients.values.forEach { control?.disconnectAfferFree(it) }

        fun send(sample: Bundle?) {
            val count = beginBroadcast()
            try {
                for (index in 0 until count) {
                    val listener = getBroadcastItem(index)
                    try {
                        if (sample == null) listener.onDisconnected() else listener.onMetrics(Bundle(sample))
                    } catch (_: RemoteException) {
                        // RemoteCallbackList removes dead callers.
                    } catch (_: RuntimeException) {
                        // A broken local listener must not interrupt other clients.
                    }
                }
            } finally {
                finishBroadcast()
            }
        }
    }

    @Volatile private var subscribers: Subscribers? = null
    @Volatile private var last: Bundle? = null

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        // Also check a Binder passed on by a different app.
        if (code in IBinder.FIRST_CALL_TRANSACTION..IBinder.LAST_CALL_TRANSACTION) {
            context.enforceCallingOrSelfPermission("${context.packageName}.permission.AFFERFREE", "Read equipment")
        }
        return super.onTransact(code, data, reply, flags)
    }

    override fun getLatest(): Bundle? = last?.takeIf { subscribers != null && isFresh(it) }?.let(::Bundle)

    override fun getConnectionError(): String? = when {
        subscribers == null -> "Grupetto provider unavailable. Check for standalone AfferFree."
        isFresh(last) -> null
        last != null -> "Equipment readings timed out"
        usbOnly -> "Waiting for direct USB readings"
        else -> status()
    }

    @Synchronized override fun subscribe(listener: IMetricsListener?) {
        requireNotNull(listener) { "Missing listener" }
        val targets = checkNotNull(subscribers) { "Grupetto provider unavailable" }
        val key = listener.asBinder()
        val uid = Binder.getCallingUid()
        if (targets.clients[key]?.uid == uid) return
        check(key !in targets.clients && targets.clients.size < 64) { "Unable to register listener" }
        if (targets.register(listener)) targets.clients[key] = AfferFreeClient(uid)
    }

    @Synchronized override fun unsubscribe(listener: IMetricsListener?) {
        val targets = subscribers ?: return
        if (listener == null || targets.clients[listener.asBinder()]?.uid != Binder.getCallingUid()) return
        targets.unregister(listener)
        targets.forget(listener.asBinder())
    }

    @Synchronized override fun setResistance(percent: Int) {
        context.enforceCallingOrSelfPermission("${context.packageName}.permission.CONTROL_BIKE_RESISTANCE",
            "Change Bike+ resistance")
        require(percent in 0..100) { "Resistance must be 0–100" }
        val client = subscribers?.clients?.values?.firstOrNull { it.uid == Binder.getCallingUid() }
        check(client != null) { "Subscribe before requesting resistance" }
        val sample = last
        check(sample?.getString(MACHINE) == BIKE_PLUS && isFresh(sample) &&
            !sample.containsKey(TARGET_WATTS) && sample.getInt(POWER_MODE, 0) == 0 &&
            control?.requestAfferFreeResistance(client, percent) == true) { "Bike+ control unavailable" }
    }

    @Synchronized fun enable() {
        if (subscribers == null) subscribers = Subscribers()
    }

    /** Called on the serial delivery dispatcher. Never hold a service lock across a callback. */
    fun publish(frame: Bundle?) {
        val sample = frame?.takeIf { (!usbOnly || it.getString(SOURCE) == USB) && isFresh(it) }
        val targets = synchronized(this) {
            val current = subscribers ?: return
            if (sample == null && last == null) return
            last = sample
            if (sample == null) current.disarm()
            current
        }
        targets.send(sample)
    }

    @Synchronized fun disable() {
        val old = subscribers ?: return
        subscribers = null
        // Revocation ends every subscription, including clients still waiting for a reading.
        val notify = old.registeredCallbackCount > 0
        last = null
        old.disarm()
        old.clients.clear()
        // Rebinding creates a fresh list. Finish any pending delivery before the disconnect.
        if (notify) delivery.launch { old.send(null) }.invokeOnCompletion { old.kill() }
        else old.kill()
    }

    private fun unsupported(): Nothing = throw UnsupportedOperationException("Grupetto supports only Bike+ resistance")
    override fun setTargetPower(watts: Int) = unsupported()
    override fun stopTargetPower() = unsupported()
    override fun setMotorPosition(position: Int) = unsupported()
    override fun homeMotor() = unsupported()
    override fun calibrateBike() = unsupported()
    override fun setSpeed(tenthsMph: Int) = unsupported()
    override fun setIncline(tenthsPercent: Int) = unsupported()
    override fun stopBelt() = unsupported()
}
