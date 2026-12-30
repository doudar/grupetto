package com.spop.poverlay.core

import org.afferfree.Machine

/**
 * Arbitration priority for apps sharing the single Android BLE GATT database / Peloton hardware.
 * Higher priority may cooperatively ask a lower-priority passive broadcaster to yield.
 */
enum class BridgeRole(val priority: Int) {
    PASSIVE_BRIDGE(1),
    ACTIVE_WORKOUT(2),
}

/**
 * Configuration for the kernel-enforced `127.0.0.1` single-owner arbitration lock.
 * Disabled by default for unit tests; enabled by host apps coordinating across processes.
 */
data class BridgeArbiterConfig(
    val enabled: Boolean = false,
    val port: Int = DefaultPort,
    val role: BridgeRole = BridgeRole.PASSIVE_BRIDGE,
    val ownerId: String = "grupetto",
    val handoffCooldownMs: Long = 400L,
) {
    companion object {
        const val DefaultPort = 18269
    }
}

/**
 * Host-provided configuration for headless BLE/DirCon outbound transports, replacing direct
 * `GrupettoApplication`, `ConfigurationRepository`, and `BuildConfig` lookups.
 *
 * When [advertisedName] is null (the default for library consumers), `:bike-bridge` advertises a
 * standardized Peloton hardware name derived from `machineModelNumber` (e.g., `"Peloton Bike+"`,
 * `"Peloton Bike"`, `"Peloton Tread"`, capped at 16 UTF-8 bytes so the 31-byte BLE scan response
 * fits alongside `GRUP-<serial>` manufacturer data). Note that Android's BLE advertising
 * `setIncludeDeviceName(true)` uses the shared system `BluetoothAdapter.setName(...)`, so starting
 * the bridge updates the tablet's Bluetooth adapter name to match. Host apps that need a legacy
 * brand name (such as Grupetto's own `:app`) can pass an explicit [advertisedName].
 *
 * [enableLifecycleBroadcastReceiver] defaults to `false` for library consumers (use in-process
 * `BleServer.publishRideLifecycle(...)` instead) so apps that do not declare a custom
 * `${applicationId}.permission.PUBLISH_RIDE_LIFECYCLE` permission in their manifest are never
 * exposed to permission squatting.
 */
data class BleBridgeConfig(
    val versionInfo: AppVersionInfo = AppVersionInfo(),
    val advertisedName: String? = null,
    val manufacturerName: String = "Grupetto",
    val platformProvider: (() -> String?)? = null,
    val directControllerProvider: (() -> Machine?)? = null,
    val serialNumberProvider: (() -> String?)? = null,
    val bikeIdProvider: (() -> String)? = null,
    val preferencesName: String = CoreStorageConstants.ConfigurationPrefsName,
    val serialNumberPrefKey: String = CoreStorageConstants.SerialNumberPrefKey,
    val enableLifecycleBroadcastReceiver: Boolean = false,
    val arbiterConfig: BridgeArbiterConfig = BridgeArbiterConfig(),
)
