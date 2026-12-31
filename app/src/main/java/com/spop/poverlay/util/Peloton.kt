package com.spop.poverlay.util

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.afferfree.Machine
import timber.log.Timber
import kotlin.math.pow
import kotlin.math.sqrt

private const val PelotonBrand = "Peloton"

val IsRunningOnPeloton by lazy { Build.BRAND == PelotonBrand }

/** A G700 or PLTN-ATR tablet alone does not distinguish an original Bike from a Bike+. */
internal fun isG700CrossTrainerModel(model: String): Boolean {
    return model.contains("G700", ignoreCase = true) || model.startsWith("PLTN-ATR", ignoreCase = true)
}

val IsG700CrossTrainer by lazy { isG700CrossTrainerModel(Build.MODEL) }

/** Only an explicit V1 platform identifies an original Bike on a shared G700 tablet. */
internal fun isG700OriginalBike(model: String, platform: String?): Boolean =
    platform?.trim().equals("v1", ignoreCase = true) && isG700CrossTrainerModel(model)

/**
 * Check whether the device runs the "Topaz" tablet (`PLTN-TTR01` / `PLTN-TTR01-2`).
 *
 * This identifies the TABLET, **not** the machine. Peloton's own FactoryTest APK defines
 * `isTopaz() { return Build.MODEL.startsWith("PLTN-TTR01"); }`, and
 * `com.peloton.sensor.client.HardwareType.isTopaz()` returns true for TITAN (Bike+),
 * PRISM (Tread) and CAESAR (Row) alike — all three ship the same tablet. The model string
 * therefore CANNOT be used to select the tread code path; use [isTreadPlatform] with
 * [readPelotonPlatform] instead. Kept only for logging/diagnostics.
 */
internal fun isTreadModel(model: String): Boolean {
    return model.startsWith("PLTN-TTR01", ignoreCase = true)
}

/** The variant distinguishes FlatIron from its Titan parent on Affernet 3.x. */
fun readPelotonPlatform(context: Context): String? = Machine.readPlatform { key ->
    try {
        Settings.Global.getString(context.contentResolver, key)
    } catch (e: RuntimeException) {
        Timber.w(e, "Unable to read %s", key)
        null
    }
}

/**
 * True only for the Tread (PRISM) platform.
 *
 * A missing, empty or unreadable value is deliberately NOT a Tread: putting a Tread on
 * the bike HUD is cosmetic, whereas binding a Bike+ to `ITreadInterface` is not. We do
 * not fall back to the model string, because the model identifies the shared tablet.
 *
 * Prefixed variants (`prism-l`, `prism-b`) are accepted because some builds write the
 * variant into `peloton_platform` as well as `peloton_platform_variant`; the separator is
 * required so unrelated values that merely start with "prism" do not match.
 */
fun isTreadPlatform(platform: String?): Boolean = Machine.platform(platform) == Machine.TREAD

/**
 * All Peloton bikes start with model "PLTN-T". Treadmills and Rows share that tablet
 * prefix too, so this is only consulted after [isTreadPlatform] has ruled out a Tread.
 * Note: G700 is handled separately.
 */
internal fun isBikePlusModel(model: String): Boolean = model.contains("PLTN-T")

val IsBikePlus by lazy { isBikePlusModel(Build.MODEL) }

/** Device Information Model Number when the machine cannot be identified. */
const val GenericModelNumber = "Grupetto FTMS"

/**
 * The Device Information Model Number (0x2A24) Grupetto advertises, naming the machine so
 * BLE clients (e.g. SmartSpin2k) can apply machine-specific behaviour without any setting.
 * The Manufacturer Name stays "Grupetto", which is how clients recognise Grupetto itself.
 *
 * Only machines we can identify for certain get a name; anything else keeps
 * [GenericModelNumber], so clients fall back to their generic behaviour:
 * - Treadmill platforms take priority over the shared tablet. A G700 on V1 is an original Bike.
 * - Otherwise `peloton_platform` decides, because Bike+, Tread and Row share one tablet.
 * - With no platform, a non-Topaz Peloton tablet is the Gen 1 Bike (the same rule
 *   [com.spop.poverlay.sensor.selectSensor] uses); a Topaz tablet stays unknown.
 */
fun machineModelNumber(isRunningOnPeloton: Boolean, model: String, platform: String?,
                       controller: Machine? = null): String {
    if (!isRunningOnPeloton) return GenericModelNumber
    when (Machine.controller(platform, controller)) {
        Machine.AURORA -> return "Peloton Tread+"
        Machine.TREAD -> return "Peloton Tread"
        Machine.CAESAR -> return "Peloton Row"
        Machine.FLATIRON -> return "Peloton FlatIron"
        Machine.PHOENIX -> return "Peloton Phoenix"
        Machine.V3, Machine.UNSUPPORTED -> return GenericModelNumber
        else -> Unit
    }
    if (isG700CrossTrainerModel(model) && !isG700OriginalBike(model, platform)) return "Peloton Cross Trainer"
    val machine = platform?.trim()?.lowercase()
    return when {
        machine == "titan" -> "Peloton Bike+"
        machine == "v1" -> "Peloton Bike"
        machine.isNullOrEmpty() && !isBikePlusModel(model) -> "Peloton Bike"
        else -> GenericModelNumber
    }
}

/**
 * Short machine prefix for the compact `<= 11`-byte BLE/DirCon broadcast name (`Model + ID` mode).
 *
 * Kept next to [machineModelNumber] so both share the exact same hardware classification and cannot
 * drift apart. FlatIron maps to `"Bike+"` (part of the Bike+ family per [Machine.readPlatform]);
 * Phoenix/V3/unknown fall back to [com.spop.poverlay.ble.BikeBroadcastName.FallbackPrefix] because
 * `"Phoenix 1909"` would exceed the 11-byte cap.
 */
fun shortMachineName(
    isRunningOnPeloton: Boolean,
    model: String,
    platform: String?,
    controller: Machine? = null,
): String {
    if (!isRunningOnPeloton) return com.spop.poverlay.ble.BikeBroadcastName.FallbackPrefix
    when (Machine.controller(platform, controller)) {
        Machine.AURORA -> return "Tread+"
        Machine.TREAD -> return "Tread"
        Machine.CAESAR -> return "Row"
        Machine.FLATIRON -> return "Bike+"
        Machine.PHOENIX, Machine.V3, Machine.UNSUPPORTED ->
            return com.spop.poverlay.ble.BikeBroadcastName.FallbackPrefix
        else -> Unit
    }
    if (isG700CrossTrainerModel(model) && !isG700OriginalBike(model, platform)) return "Cross"
    val machine = platform?.trim()?.lowercase()
    return when {
        machine == "titan" -> "Bike+"
        machine == "v1" -> "Bike"
        machine.isNullOrEmpty() && !isBikePlusModel(model) -> "Bike"
        else -> com.spop.poverlay.ble.BikeBroadcastName.FallbackPrefix
    }
}


fun calculateSpeedFromPelotonV1Power(power: Float) =
        if (power < 0.1f) {
            0f
        } else {
            // https://ihaque.org/posts/2020/12/25/pelomon-part-ib-computing-speed/
            val pwrSqrt = sqrt(power)
            if (power < 26f) {
                0.057f - (0.172f * pwrSqrt) + (0.759f * pwrSqrt.pow(2)) - (0.079f * pwrSqrt.pow(3))
            } else {
                -1.635f + (2.325f * pwrSqrt) - (0.064f * pwrSqrt.pow(2)) + (0.001f * pwrSqrt.pow(3))
            }
        }
