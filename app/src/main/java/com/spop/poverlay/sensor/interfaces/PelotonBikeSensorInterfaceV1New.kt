package com.spop.poverlay.sensor.interfaces

import android.content.Context
import com.spop.poverlay.GrupettoApplication
import com.spop.poverlay.calibration.GrupettoCalibrationManager
import com.spop.poverlay.calibration.VerifiedV1Version
import com.spop.poverlay.calibration.readActiveLxx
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

        val calibration = resolveVerifiedCalibration(context, candidate.packageName)
        val sensor = V1NewCombinedSensor(
            binder = binder,
            clientName = client,
            powerCalibration = calibration,
        )
        try {
            sensor.start()
            coroutineScope {
                val verificationJob = calibration?.let { activeCalibration ->
                    launch {
                        while (isActive) {
                            runCatching { readActiveLxx(binder) }
                                .onSuccess { activeCalibration.verifyBaseline(it) }
                                .onFailure { activeCalibration.clearVerification() }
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
): GrupettoCalibrationManager? {
    if (packageName != AFFERNET_PACKAGE) {
        return null
    }
    val installedVersion = context.packageManager.getPackageInfo(packageName, 0).versionCode.toLong()
    if (installedVersion != VerifiedV1Version) {
        return null
    }
    return (context.applicationContext as? GrupettoApplication)?.grupettoCalibration
}
