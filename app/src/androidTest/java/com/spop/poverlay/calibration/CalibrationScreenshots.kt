package com.spop.poverlay.calibration

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/** Optional intermediate screenshots. Leave failure diagnostics to the test rules. */
internal fun saveCalibrationScreenshot(name: String, external: Boolean = false) {
    if (InstrumentationRegistry.getArguments().getString("uiDiagnosticsPassed") != "true") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val directory = if (external) checkNotNull(context.getExternalFilesDir(null)) else context.cacheDir
    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        File(directory, name).outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        bitmap.recycle()
    }
}
