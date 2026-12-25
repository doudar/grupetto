package com.spop.poverlay.sensor

import com.spop.poverlay.sensor.discovery.BikeProtocol
import com.spop.poverlay.sensor.interfaces.EquipmentProvider
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val bikeConnectionHistory = BikeConnectionHistory()
internal fun recentBikeMessages(): List<String> = bikeConnectionHistory.snapshot()

/** Process-local connection events only. Never copy logcat, service names or arbitrary exception
 * text into a report the rider may photograph. Format the clock only when opening the report. */
internal class BikeConnectionHistory {
    private val entries = ArrayDeque<Pair<Long, String>>()

    @Synchronized private fun add(message: String) {
        // A missing controller can produce the same waiting reason every few seconds.
        if (entries.lastOrNull()?.second == message) return
        if (entries.size == 12) entries.removeFirst()
        entries.addLast(System.currentTimeMillis() to message)
    }

    fun snapshot(): List<String> {
        val copy = synchronized(this) { entries.toList() }
        val time = SimpleDateFormat("HH:mm:ss", Locale.US)
        return copy.map { (at, message) -> "${time.format(Date(at))} $message" }
    }

    fun connected(provider: EquipmentProvider, protocol: BikeProtocol?, detail: String = "") {
        val source = when (detail) {
            " · USB", " · SensorData", " · MetricsService" -> detail
            else -> ""
        }
        add("${protocol?.label ?: provider.label} connected$source")
    }

    fun problem(provider: EquipmentProvider, reason: String, protocol: BikeProtocol? = null, waiting: Boolean = false) {
        val state = if (waiting) "waiting" else "failed"
        add("${protocol?.label ?: provider.label} $state · ${safeBikeReason(reason)}")
    }

    fun retrying() = add("Readings timed out · retrying without Affernet")
    fun noServices() = add("No accessible original Bike services")
    fun noController() = add("No supported AfferFree controller detected")
    fun scanComplete(verified: Int, checked: Int) = add("Service scan · $verified verified of $checked checked")
    fun passive(held: Boolean) = add(if (held) "Holding Affernet for Bike SensorData" else "Passive Affernet binding unavailable")
    fun stopRequested(denied: Boolean) = add(if (denied) "Android denied stopping Affernet" else "Requested Affernet stop")
    fun selectedService(protocol: BikeProtocol, connected: Boolean, reason: String) {
        if (connected) add("Manual · ${protocol.label} connected")
        else add("Manual · ${protocol.label} · ${safeBikeReason(reason.substringAfter("Selected service unavailable: "))}")
    }
}

internal fun safeBikeReason(reason: String): String = when (reason) {
    "Waiting for equipment", "Retrying without Affernet…", "Waiting for bike readings",
    "Connect one supported USB controller and restart Grupetto.",
    "Native service unavailable. No supported AfferFree controller detected." -> reason
    "No bike readings. Choose another service or use automatic selection." -> "No bike readings from selected service"
    "Affernet may be using the sensor connection. Reopen Diagnostics to check." -> "Affernet may be using the sensor connection"
    "Bike SensorData unavailable (probe)", "Bike SensorData unavailable (component)",
    "Bike SensorData unavailable (null binding)", "Bike SensorData unavailable",
    "Bike SensorData access denied", "Cannot bind Bike SensorData", "Bike SensorData disconnected",
    "Bike SensorData binding lost", "Bike SensorData offline", "Bike SensorData interrupted",
    "Unlock the tablet to use Bike SensorData", "Waiting for Bike readings", "AfferFree disconnected",
    "USB access required", "USB access denied", "USB host unavailable", "USB timeout or disconnect",
    "Connect only one controller", "telemetry timed out", "access denied", "FTDI line error",
    "Unavailable", "Access denied", "Bind failed", "Wrong interface", "Registration failed",
    "No callbacks", "No bike data", "Invalid bike data", "Unreadable data", "Stream stalled",
    "Failed to register callback", "Failed to register tread callback",
    "Standalone AfferFree permission not granted" -> reason
    "Bike service bindService returned false" -> "bind rejected"
    "Bike service returned a null binder", "Bike service returned a null binding" -> "null binding"
    "Bike service binding died" -> "binding lost"
    "No Bike USB adapter or supported built-in Bike sensor found." -> "no Bike adapter or built-in sensor"
    else -> when {
        reason.startsWith("Unsupported Binder interface") ||
            (reason.startsWith("Unexpected ") && reason.endsWith(" interface")) -> "wrong interface"
        reason.startsWith("Bike SensorData timeout") || reason.startsWith("No SensorData reply") ||
            reason == "Stale SensorData round" -> "SensorData timeout"
        reason.startsWith("Invalid SensorData") || reason.startsWith("Oversized SensorData") -> "invalid SensorData reply"
        reason.endsWith("USB controller found.") -> "USB controller missing"
        reason.contains("interface busy") -> "USB interface busy"
        reason.startsWith("Permission Denial") || reason.contains("permission denied", ignoreCase = true) -> "permission denied"
        else -> "connection error"
    }
}
