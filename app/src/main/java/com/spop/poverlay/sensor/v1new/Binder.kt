package com.spop.poverlay.sensor.v1new

import android.content.Context
import android.content.Intent
import com.spop.poverlay.sensor.BoundBikeService
import com.spop.poverlay.sensor.bindBikeService

const val SERVICE_ACTION = "com.onepeloton.affernetservice.IV1Interface"

private const val AFFERNET_PACKAGE = "com.onepeloton.affernetservice"

/**
 * Selects the primary V1 service candidate for calibration and verifies that it is the
 * native Affernet service package.
 */
internal fun calibrationV1Service(candidates: List<V1ServiceCandidate>): V1ServiceCandidate {
    val primary = selectV1BikeServices(candidates).firstOrNull()
        ?: throw IllegalStateException("No V1 bike service candidates available for calibration")
    check(primary.protocol == V1BikeService.Affernet && primary.packageName == AFFERNET_PACKAGE) {
        "Calibration requires verified Affernet service ($AFFERNET_PACKAGE), found ${primary.protocol} (${primary.packageName})"
    }
    return primary
}

/**
 * Binds to the verified V1 Peloton bike service.
 *
 * Uses the primary reader's exact Intent identity so Android groups bindings together:
 * Affernet 2.4.490 stops V1 communication in `onUnbind` for each distinct Intent binding group.
 */
suspend fun getV1NewBinder(
    context: Context,
    intentFactory: () -> Intent = {
        calibrationV1Service(discoverV1BikeServices(context)).createIntent()
    },
): BoundBikeService = bindBikeService(context, intentFactory)
