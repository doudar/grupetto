package com.spop.poverlay.sensor.interfaces

import android.content.Context
import android.content.pm.PackageManager
import com.spop.poverlay.core.PowerCalibrationProvider
import com.spop.poverlay.sensor.callbackClient
import com.spop.poverlay.sensor.discovery.BikeProtocol
import com.spop.poverlay.sensor.discovery.readBikeDescriptor
import com.spop.poverlay.sensor.discovery.withKnownBikeTelemetry
import com.spop.poverlay.sensor.v1new.V1BikeService
import com.spop.poverlay.sensor.v1new.V1NewCombinedSensor
import com.spop.poverlay.sensor.v1new.V1ServiceCandidate
import com.spop.poverlay.sensor.v1new.validateV1ServiceDescriptor
import com.spop.poverlay.sensor.withBikeService
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val AFFERNET_PACKAGE = "com.onepeloton.affernetservice"
private const val DEFAULT_CLIENT_NAME = "Grupetto"
private const val CALIBRATION_VERIFY_INTERVAL_MS = 5_000L

/**
 * Binds to an original Peloton Bike V1 service candidate, validates its Binder descriptor,
 * and streams telemetry to [consume] with optional verified power-calibration support.
 */
internal suspend fun withOriginalBike(
    context: Context,
    candidate: V1ServiceCandidate,
    allowCalibration: Boolean,
    powerCalibration: PowerCalibrationProvider? = null,
    debugLogging: Boolean = false,
    consume: suspend (SensorInterface) -> Unit,
) {
    withBikeService(context, candidate::createIntent) { binder ->
        validateV1ServiceDescriptor(candidate.protocol, readBikeDescriptor(binder))
        val client = context.callbackClient(candidate.packageName, DEFAULT_CLIENT_NAME)
        if (candidate.protocol == V1BikeService.SensorData || !allowCalibration) {
            val protocol = if (candidate.protocol == V1BikeService.SensorData) {
                BikeProtocol.SensorData
            } else {
                BikeProtocol.AffernetV1
            }
            withKnownBikeTelemetry(binder, protocol, client, consume)
            return@withBikeService
        }

        val calibration = resolveVerifiedCalibration(context, candidate.packageName, powerCalibration)
        val sensor = V1NewCombinedSensor(
            binder = binder,
            clientName = client,
            powerCalibration = calibration,
            debugLogging = debugLogging,
        )
        try {
            sensor.start()
            coroutineScope {
                val verificationJob = calibration?.let { activeCalibration ->
                    launch {
                        while (isActive) {
                            activeCalibration.verifyBaselineFromBinder(binder)
                            delay(CALIBRATION_VERIFY_INTERVAL_MS)
                        }
                    }
                }
                try {
                    consume(sensor)
                } finally {
                    verificationJob?.cancel()
                }
            }
        } finally {
            calibration?.clearVerification()
            sensor.stop()
        }
    }
}

@Suppress("DEPRECATION")
private fun resolveVerifiedCalibration(
    context: Context,
    packageName: String,
    powerCalibration: PowerCalibrationProvider?,
): PowerCalibrationProvider? {
    if (powerCalibration == null || packageName != AFFERNET_PACKAGE) {
        return null
    }
    val installedVersion = try {
        context.packageManager.getPackageInfo(packageName, 0).versionCode.toLong()
    } catch (_: PackageManager.NameNotFoundException) {
        return null
    }
    return if (installedVersion == powerCalibration.verifiedAffernetVersionCode) {
        powerCalibration
    } else {
        null
    }
}
