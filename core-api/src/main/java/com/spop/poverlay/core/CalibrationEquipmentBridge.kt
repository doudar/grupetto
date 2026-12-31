package com.spop.poverlay.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

enum class CalibrationProviderKind {
    Affernet,
    AfferFree,
}

/**
 * Minimal bridge allowing headless calibration capture to inspect eligibility and retain an
 * AfferFree reader without depending on `:peloton-sensors` concrete classes.
 */
interface CalibrationEquipmentBridge {
    val activeCalibrationProvider: CalibrationProviderKind?
    fun retainForCapture(scope: CoroutineScope): Job
}
