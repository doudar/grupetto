package com.spop.poverlay.sensor.discovery

import com.spop.poverlay.BuildConfig
import com.spop.poverlay.GrupettoApplication
import com.spop.poverlay.core.AppVersionInfo
import com.spop.poverlay.sensor.SensorSelection
import com.spop.poverlay.sensor.interfaces.EquipmentStatus

internal suspend fun GrupettoApplication.generateBikeReport(
    status: EquipmentStatus?,
    readings: String,
    selection: SensorSelection = sensorSelection,
): BikeReport = generateBikeReport(
    discovery = bikeServiceDiscovery,
    platform = platform,
    status = status,
    readings = readings,
    selection = selection,
    versionInfo = AppVersionInfo(
        appName = "Grupetto",
        versionName = BuildConfig.VERSION_NAME,
        versionCode = BuildConfig.VERSION_CODE,
        buildType = BuildConfig.BUILD_TYPE,
        debug = BuildConfig.DEBUG,
    ),
    emulatedLabel = emulatedModel?.label,
    metricsResult = equipment?.metricsResult ?: "Not tried",
    captured = if (selection == SensorSelection.TreadPlus && emulatedModel == null) equipment?.auroraSnapshot() else null,
    probeV1 = equipment?.probeV1 == true,
    liveAurora = equipment?.liveAurora == true,
)
