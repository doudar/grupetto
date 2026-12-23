package com.spop.poverlay.sensor.interfaces

import android.content.Context
import com.spop.poverlay.GrupettoApplication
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

/** Only the verified native V1 connection can read the live calibration table and bike identity. */
internal suspend fun withOriginalBike(
    context: Context,
    candidate: V1ServiceCandidate,
    allowCalibration: Boolean,
    consume: suspend (SensorInterface) -> Unit,
) = withBikeService(context, candidate::createIntent) { binder ->
    validateV1ServiceDescriptor(candidate.protocol, readBikeDescriptor(binder))
    val client = context.callbackClient(candidate.packageName, "Grupetto")
    if (candidate.protocol == V1BikeService.SensorData || !allowCalibration) {
        val protocol = if (candidate.protocol == V1BikeService.SensorData) BikeProtocol.SensorData else BikeProtocol.AffernetV1
        return@withBikeService withKnownBikeTelemetry(binder, protocol, client, consume)
    }
    @Suppress("DEPRECATION")
    val calibration = if (candidate.packageName == "com.onepeloton.affernetservice" &&
        context.packageManager.getPackageInfo(candidate.packageName, 0).versionCode.toLong() == VerifiedV1Version
    ) (context.applicationContext as? GrupettoApplication)?.grupettoCalibration else null
    val sensor = V1NewCombinedSensor(binder, client, powerCalibration = calibration)
    try {
        sensor.start()
        coroutineScope {
            val verification = calibration?.let { model -> launch {
                while (isActive) {
                    runCatching { readActiveLxx(binder) }
                        .onSuccess { model.verifyBaseline(it) }.onFailure { model.clearVerification() }
                    delay(5_000)
                }
            } }
            try { consume(sensor) } finally { verification?.cancel() }
        }
    } finally {
        calibration?.clearVerification()
        sensor.stop()
    }
}
