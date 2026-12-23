package com.spop.poverlay.sensor

import android.content.Context
import android.content.pm.PackageManager

/** Only the 2.4.444 factory service takes just a callback binder on register/unregister.
 * Resolve once per binding, never during sensor updates. Leave third-party readers alone. */
@Suppress("DEPRECATION")
internal fun Context.callbackClient(pkg: String, name: String): String? {
    if (pkg != "com.onepeloton.affernetservice") return name
    val code = try {
        packageManager.getPackageInfo(pkg, 0).versionCode
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    }
    return name.takeUnless { code == 2040444 }
}
