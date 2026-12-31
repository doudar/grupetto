package com.spop.poverlay.util

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.afferfree.Machine
import timber.log.Timber
import kotlin.math.sqrt

const val GenericModelNumber = "Grupetto FTMS"

val IsRunningOnPeloton: Boolean by lazy { Build.BRAND == "Peloton" }

internal fun isG700CrossTrainerModel(model: String): Boolean =
    model.contains("G700", ignoreCase = true) || model.startsWith("PLTN-ATR", ignoreCase = true)

val IsG700CrossTrainer: Boolean by lazy { isG700CrossTrainerModel(Build.MODEL) }

internal fun isG700OriginalBike(model: String, platform: String?): Boolean =
    platform?.trim().equals("v1", ignoreCase = true) && isG700CrossTrainerModel(model)

/**
 * Checks whether the tablet is a Topaz (`PLTN-TTR01`) unit. Because Bike+, Tread, and Row all
 * share the Topaz tablet, this identifies the tablet only and must NOT be used to select the
 * Tread code path; use [isTreadPlatform] with [readPelotonPlatform] instead.
 */
internal fun isTreadModel(model: String): Boolean =
    model.startsWith("PLTN-TTR01", ignoreCase = true)

fun readPelotonPlatform(context: Context): String? =
    Machine.readPlatform { key ->
        try {
            Settings.Global.getString(context.contentResolver, key)
        } catch (e: RuntimeException) {
            Timber.w(e, "Unable to read %s", key)
            null
        }
    }

/**
 * True only for the Tread (PRISM) platform. A missing, empty, or unreadable platform value is
 * deliberately NOT treated as a Tread so Bike+ tablets never bind `ITreadInterface`.
 */
fun isTreadPlatform(platform: String?): Boolean =
    Machine.platform(platform) == Machine.TREAD

internal fun isBikePlusModel(model: String): Boolean =
    model.contains("PLTN-T")

val IsBikePlus: Boolean by lazy { isBikePlusModel(Build.MODEL) }

/**
 * Resolves the human-readable model number advertised over FTMS for the detected Peloton hardware.
 */
fun machineModelNumber(
    isRunningOnPeloton: Boolean,
    model: String,
    platform: String?,
    controller: Machine? = null,
): String {
    if (!isRunningOnPeloton) {
        return GenericModelNumber
    }
    when (Machine.controller(platform, controller)) {
        Machine.AURORA -> return "Peloton Tread+"
        Machine.TREAD -> return "Peloton Tread"
        Machine.CAESAR -> return "Peloton Row"
        Machine.FLATIRON -> return "Peloton FlatIron"
        Machine.PHOENIX -> return "Peloton Phoenix"
        Machine.V3, Machine.UNSUPPORTED -> return GenericModelNumber
        else -> Unit
    }
    if (isG700CrossTrainerModel(model) && !isG700OriginalBike(model, platform)) {
        return "Peloton Cross Trainer"
    }
    val normalized = platform?.trim()?.lowercase()
    return when {
        normalized == "titan" -> "Peloton Bike+"
        normalized == "v1" -> "Peloton Bike"
        normalized.isNullOrEmpty() && !isBikePlusModel(model) -> "Peloton Bike"
        else -> GenericModelNumber
    }
}

/**
 * Computes virtual speed in mph from power in watts using the published PeloMon Part Ib
 * empirical piecewise cubic polynomial in sqrt(power):
 * https://ihaque.org/posts/2020/12/25/pelomon-part-ib-computing-speed/
 */
fun calculateSpeedFromPelotonV1Power(power: Float): Float {
    if (power < 0.1f) {
        return 0f
    }
    val r = sqrt(power)
    val r2 = r * r
    val r3 = r2 * r
    return if (power < 26f) {
        0.057f - 0.172f * r + 0.759f * r2 - 0.079f * r3
    } else {
        -1.635f + 2.325f * r - 0.064f * r2 + 0.001f * r3
    }
}
