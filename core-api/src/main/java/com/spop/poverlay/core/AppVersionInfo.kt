package com.spop.poverlay.core

/**
 * Host application metadata injected into headless library modules instead of referencing
 * app-specific `BuildConfig`.
 */
data class AppVersionInfo(
    val appName: String = "Grupetto",
    val versionName: String = "0.0.0",
    val versionCode: Int = 0,
    val buildType: String = "release",
    val debug: Boolean = false,
)
