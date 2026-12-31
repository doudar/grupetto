package com.spop.poverlay.core

/**
 * Persisted SharedPreferences file names, keys, and Binder interface descriptors shared across
 * headless modules. Never derive these from a library module namespace or class name so app
 * upgrades preserve existing rider settings and calibration data.
 */
object CoreStorageConstants {
    const val ConfigurationPrefsName = "configuration"
    const val SerialNumberPrefKey = "serialNumber"

    const val BikeShiftSizeKey = "bikeShiftSize"
    const val BikeProportionalGainKey = "bikeProportionalGain"
    const val BikeWattsPerShiftKey = "bikeWattsPerShift"
    const val BikeInclineSensitivityKey = "bikeInclineSensitivity"
    const val BikeRampRateKey = "bikeRampRate"

    const val V1InterfaceDescriptor = "com.onepeloton.affernetservice.IV1Interface"
}
