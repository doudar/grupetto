package com.spop.poverlay.sensor.v2

import android.content.Context
import android.content.Intent
import com.spop.poverlay.sensor.BoundBikeService
import com.spop.poverlay.sensor.bindBikeService

const val SERVICE_ACTION = "com.onepeloton.affernetservice.IBikeInterface"

private const val AFFERNET_PACKAGE = "com.onepeloton.affernetservice"

/**
 * Binds to the V2 (Bike+) Affernet service interface.
 */
suspend fun getV2Binder(
    context: Context,
    intentFactory: () -> Intent = { Intent(SERVICE_ACTION).setPackage(AFFERNET_PACKAGE) },
): BoundBikeService = bindBikeService(context, intentFactory)
