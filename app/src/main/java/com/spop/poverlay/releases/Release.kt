package com.spop.poverlay.releases

import android.net.Uri
import com.spop.poverlay.BuildConfig
import java.util.*

data class Release(
    // Git Tag
    val tagName: String,
    // Release title in Github
    val friendlyName: String,
    val createdAt: Date,
    val url: Uri,
    val apk: ReleaseApk? = null
) {
    val isUpdateAvailable = isNewerRelease(tagName, BuildConfig.VERSION_NAME)
}

private val versionTag = Regex("""v(\d+)\.(\d+)\.(\d+)""", RegexOption.IGNORE_CASE)

internal fun isNewerRelease(tag: String, installed: String): Boolean {
    fun parts(value: String) = versionTag.matchEntire(value)?.destructured?.toList()
        ?.map { it.toBigInteger() }

    val candidate = parts(tag) ?: return false
    // The very first published APK used "1.0" for v0.0.1.
    val current = parts(if (installed == "1.0") "v0.0.1" else installed) ?: return false
    for (index in candidate.indices) {
        if (candidate[index] != current[index]) return candidate[index] > current[index]
    }
    return false
}

data class ReleaseApk internal constructor(val url: String, val size: Long)

internal fun officialReleaseApk(tag: String, name: String, url: String, size: Long): ReleaseApk? {
    if (!versionTag.matches(tag) || name != "grupetto-$tag.apk" || size <= 0) return null
    if (url != "https://github.com/doudar/grupetto/releases/download/$tag/$name") return null
    return ReleaseApk(url, size)
}
