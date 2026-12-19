package org.afferfree

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Binder
import android.os.Build
import android.os.UserManager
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
// Keep an ungranted FTDI device available for an explicit Diagnostics request only.
private fun UsbManager.controller() = UsbPort.find(this) ?:
    deviceList.values.singleOrNull { it.machine() == Machine.BIKE }

/** Used only when the tablet doesn't identify its platform. FTMS needs the type before advertising. */
internal fun attachedMachine(context: Context): Machine = try {
    context.usb()?.controller()?.machine() ?: Machine.NONE
} catch (_: SecurityException) {
    Machine.NONE
} catch (_: IOException) {
    Machine.NONE
}

internal fun isOriginalBike(model: String) =
    Build.VERSION.SDK_INT >= 24 && SensorDataLink.supports(model)

private class EquipmentSource(private val context: Context, private val machine: Machine) {
    private val manager by lazy { context.usb() ?: throw IOException("USB host unavailable") }

    private fun controller(): UsbDevice {
        val device = manager.controller() ?: throw IOException(when (machine) {
            Machine.BIKE -> "No Bike USB adapter or supported built-in Bike sensor found."
            else -> "No ${machine.label} USB controller found."
        })
        if (device.machine() != machine) throw IOException("Expected a ${machine.label} USB controller.")
        return device
    }

    fun sensorData(): SensorDataLink? {
        if (Build.VERSION.SDK_INT < 24 || !SensorDataLink.supports(Build.MODEL)) return null
        // A deliberately selected FTDI adapter takes precedence. Unrelated, ungranted
        // adapters must not prevent the tablet from using its internal serial reader.
        val usb = context.usb()
        if (usb != null && UsbPort.find(usb) != null) return null
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) {
            throw IOException("Unlock the tablet to use Bike SensorData")
        }
        if (!SensorDataLink.available(context)) {
            if (usb?.controller() != null) throw UsbPermissionRequired()
            throw IOException("Bike SensorData unavailable")
        }
        return SensorDataLink(context.applicationContext)
    }

    fun open(): UsbPort {
        val device = controller()
        if (!manager.hasPermission(device)) throw UsbPermissionRequired()
        return UsbPort.open(manager, device)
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
        private val source = EquipmentSource(this@AfferFreeService, machine)
        private val reader = AfferFreeReader(machine, source::sensorData, source::open)
        val events = reader.events
            .catch { emit(Waiting(it.message ?: "Equipment unavailable")) }
            .buffer(0)
            .shareIn(scope, SharingStarted.WhileSubscribed(), replay = 0)

        fun requestAccess() = source.requestAccess()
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
