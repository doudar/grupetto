package com.spop.poverlay.sensor

import com.spop.poverlay.util.IsRunningOnPeloton
import org.afferfree.Machine
import com.spop.poverlay.util.isBikePlusModel
import com.spop.poverlay.util.isG700CrossTrainerModel
import android.os.Build

/** The sensor interface implementation chosen for the current device. */
enum class SensorSelection(val diagnostic: Machine? = null) {
    Tread, TreadPlus(Machine.AURORA), Caesar(Machine.CAESAR), Phoenix(Machine.PHOENIX),
    V3(Machine.V3), Unsupported(Machine.UNSUPPORTED), FlatIron, BikePlus, BikeV1, Dummy;

    /** Keep diagnostic identities even if a preference from an earlier install is set. */
    internal fun nativeReader(preferAfferFree: Boolean) = takeUnless { preferAfferFree && diagnostic == null }
    internal val acceptsBikeProfile get() = diagnostic == null && this != FlatIron && this != Tread
}

/**
 * Pure selection logic for which [com.spop.poverlay.sensor.interfaces.SensorInterface]
 * to construct. Kept free of Android types so it can be unit-tested with plain booleans.
 *
 * Tread is checked FIRST (before the Bike+/V1 branch) because Bike+, Tread and Row all
 * report the same tablet model (`PLTN-TTR01`), so the Bike+ model test also matches a
 * Tread. [isTread] must therefore come from the `peloton_platform` discriminator, never
 * from the model string (research doc section 8).
 */
fun selectSensor(
    isRunningOnPeloton: Boolean,
    isTread: Boolean,
    isBikePlusOrG700: Boolean,
    isTreadPlus: Boolean = false,
): SensorSelection {
    if (!isRunningOnPeloton) return SensorSelection.Dummy
    if (isTreadPlus) return SensorSelection.TreadPlus
    if (isTread) return SensorSelection.Tread
    return if (isBikePlusOrG700) SensorSelection.BikePlus else SensorSelection.BikeV1
}

/**
 * [selectSensor] driven by the two device facts: the tablet [model] (`Build.MODEL`) and
 * the machine [platform] (`Settings.Global["peloton_platform"]`, nullable). Pure, so the
 * real device combinations are unit-testable.
 */
fun selectSensorForDevice(
    isRunningOnPeloton: Boolean,
    model: String,
    platform: String?,
    attached: Machine? = null,
): SensorSelection {
    if (!isRunningOnPeloton) return SensorSelection.Dummy
    // A generic FTDI adapter alone cannot identify a Bike. Dedicated product IDs can
    // identify a controller when the platform setting is missing.
    val controller = Machine.controller(platform, attached).takeUnless {
        it == Machine.BIKE && Machine.platform(platform) != Machine.BIKE
    }
    return when (controller) {
        Machine.AURORA -> SensorSelection.TreadPlus
        Machine.CAESAR -> SensorSelection.Caesar
        Machine.PHOENIX -> SensorSelection.Phoenix
        Machine.V3 -> SensorSelection.V3
        Machine.UNSUPPORTED -> SensorSelection.Unsupported
        Machine.FLATIRON -> SensorSelection.FlatIron
        Machine.TREAD -> SensorSelection.Tread
        Machine.BIKE -> SensorSelection.BikeV1
        Machine.PLUS -> SensorSelection.BikePlus
        else -> selectSensor(true, false, isG700CrossTrainerModel(model) || isBikePlusModel(model))
    }
}

/** Share the same platform and USB snapshot with control detection. */
fun selectSensorForCurrentDevice(platform: String?, attached: Machine? = null, forced: Boolean = false) =
    selectSensorForDevice(IsRunningOnPeloton || forced, Build.MODEL, platform, attached)
