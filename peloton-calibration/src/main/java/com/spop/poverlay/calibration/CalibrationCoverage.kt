package com.spop.poverlay.calibration

import kotlin.math.exp

/** Only populated cells are colored. Lookup fallback does not invent observed coverage. */
fun calibrationCorrectionPercent(
    table: GrupettoCalibrationTable,
    samples: List<CalibrationSample>,
    includeManual: Boolean = true,
): List<Double?> {
    val counts = table.effectiveCellSampleCounts()
    val recorded = if (includeManual) emptySet() else samples.asSequence().filter { it.usableForCalibration(table.baseline) }
        .mapNotNull { calibrationCellIndex(table.baseline, it.ad, it.rpm) }.toSet()
    return List(496) { index ->
        if (counts[index] > 0 && (includeManual || index in recorded))
            100 * (exp(table.gains[index]) - 1) else null
    }
}

fun GrupettoCalibrationTable.withCalibrationCoverage(samples: List<CalibrationSample>): GrupettoCalibrationTable {
    val measured = calibrationCorrectionPercent(this, samples, includeManual = false)
    val seconds = samples.count { it.observation != null }
    return copy(
        streamSeconds = seconds,
        legacyEffortCount = samples.size - seconds,
        correctionPercent = calibrationCorrectionPercent(this, samples),
        recordedCoverage = measured.indices.filterTo(mutableSetOf()) { measured[it] != null },
    )
}
