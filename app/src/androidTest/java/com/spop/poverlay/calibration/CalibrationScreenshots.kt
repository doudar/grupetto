package com.spop.poverlay.calibration

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Optional intermediate screenshots. Leave failure diagnostics to the test rules. */
internal fun saveCalibrationScreenshot(name: String) {
    if (InstrumentationRegistry.getArguments().getString("uiDiagnosticsPassed") != "true") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        File(instrumentation.targetContext.cacheDir, name).outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        bitmap.recycle()
    }
}
