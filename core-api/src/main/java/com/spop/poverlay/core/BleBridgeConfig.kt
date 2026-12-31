package com.spop.poverlay.core

import org.afferfree.Machine

/**
 * Host-provided configuration for headless BLE/DirCon outbound transports, replacing direct
 * `GrupettoApplication`, `ConfigurationRepository`, and `BuildConfig` lookups.
 */
data class BleBridgeConfig(
    val versionInfo: AppVersionInfo = AppVersionInfo(),
    val manufacturerName: String = "Grupetto",
    val platformProvider: (() -> String?)? = null,
    val directControllerProvider: (() -> Machine?)? = null,
    val preferencesName: String = CoreStorageConstants.ConfigurationPrefsName,
    val serialNumberPrefKey: String = CoreStorageConstants.SerialNumberPrefKey,
    val enableLifecycleBroadcastReceiver: Boolean = false,
)
