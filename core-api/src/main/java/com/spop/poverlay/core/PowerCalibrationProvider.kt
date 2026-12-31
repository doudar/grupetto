package com.spop.poverlay.core

import android.os.IBinder
import android.os.Parcel

/**
 * SPI decoupling Peloton sensor readers from the calibration engine.
 * Sensor readers call into this interface without importing any calibration implementation.
 */
interface PowerCalibrationProvider {
    val verifiedAffernetVersionCode: Long

    fun afferFreePower(
        receivedMs: Long,
        watts: Double,
        rpm: Double,
        resistance: Int,
        adc: Int?,
    ): Float?

    fun correctedPowerFromParcel(parcel: Parcel, receivedMs: Long): Float?

    fun verifyBaselineFromBinder(binder: IBinder)

    fun clearVerification()
}
