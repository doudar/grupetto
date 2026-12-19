package org.afferfree

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Binder
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.shareIn

private fun Context.usb() = getSystemService(Context.USB_SERVICE) as? UsbManager
private fun UsbDevice.machine() = Machine.usb(vendorId, productId)
private fun UsbManager.controllers() = deviceList.values.filter { it.machine() != Machine.NONE }

/** Used only when the tablet doesn't identify its platform. FTMS needs the type before advertising. */
internal fun attachedMachine(context: Context): Machine = try {
    context.usb()?.controllers()?.singleOrNull()?.machine() ?: Machine.NONE
} catch (_: SecurityException) {
    Machine.NONE
}

private class UsbSource(private val context: Context, private val machine: Machine) {
    private val manager by lazy { context.usb() ?: throw IOException("USB host unavailable") }

    private fun controller(): UsbDevice {
        val devices = manager.controllers()
        if (devices.isEmpty()) throw IOException(when (machine) {
            Machine.BIKE -> "No Bike USB adapter. The original Bike needs a dedicated FTDI adapter."
            else -> "No ${machine.label} USB controller found."
        })
        val device = devices.singleOrNull() ?: throw IOException("Connect only one USB controller.")
        if (device.machine() != machine) throw IOException("Expected a ${machine.label} USB controller.")
        return device
    }

    fun open(): UsbPort {
        val device = controller()
        if (!manager.hasPermission(device)) throw UsbPermissionRequired()
        return UsbPort(manager, device)
    }

    // Only ask from Diagnostics. FTDI IDs can also identify unrelated serial adapters.
    fun requestAccess() {
        val device = controller()
        val intent = Intent("${context.packageName}.USB_RESULT").setPackage(context.packageName)
        val result = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        manager.requestPermission(device, result)
    }
}

/** Bound only by Grupetto. All consumers share one worker and one physical controller. */
class AfferFreeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var connection: LocalBinder? = null

    internal inner class LocalBinder(machine: Machine) : Binder() {
        private val usb = UsbSource(this@AfferFreeService, machine)
        private val reader = AfferFreeReader(machine, usb::open)
        val events = reader.events
            .catch { emit(Waiting(it.message ?: "USB unavailable")) }
            .buffer(0)
            .shareIn(scope, SharingStarted.WhileSubscribed(), replay = 0)

        fun requestAccess() = usb.requestAccess()
        fun setResistance(level: Int) = reader.setResistance(level)
    }

    override fun onBind(intent: Intent): Binder? {
        val machine = Machine.entries.firstOrNull { it.name == intent.getStringExtra("machine") }
            ?: return null
        return connection ?: LocalBinder(machine).also { connection = it }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
