package com.spop.poverlay.control

/** Speed model inputs used when there is no terrain from a training app. */
data class OfflineSimulationParameters(
    val grade: Float = 0f,
    val windMps: Float = 0f,
    val rollingResistance: Float = .004f,
    val dragArea: Float = .35f,
    val airDensity: Float = 1.225f,
    val drivetrainEfficiency: Float = Simulation.DEFAULT_EFFICIENCY,
    val gravity: Float = Simulation.DEFAULT_GRAVITY,
) {
    val isValid: Boolean
        get() = grade.isFinite() && windMps.isFinite() &&
            rollingResistance.isFinite() && rollingResistance >= 0f &&
            dragArea.isFinite() && dragArea >= 0f &&
            airDensity.isFinite() && airDensity >= 0f &&
            (.5f * airDensity * dragArea).isFinite() &&
            drivetrainEfficiency > 0f && drivetrainEfficiency <= 1f &&
            gravity.isFinite() && gravity > 0f

    internal fun terrain() = Simulation(
        wind = windMps,
        grade = grade,
        rolling = rollingResistance,
        drag = .5f * airDensity * dragArea,
    )
}
