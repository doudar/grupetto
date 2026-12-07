package com.spop.poverlay.releases

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material.Button
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.spop.poverlay.BuildConfig
import com.spop.poverlay.ConfigurationViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

@Composable
internal fun AboutUpdates(viewModel: ConfigurationViewModel) {
    val release by viewModel.latestRelease
    val checking by viewModel.checkingRelease
    val current = release
    Text("Version ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE}")
    Text("Device: ${Build.MODEL}", fontSize = 14.sp)
    if (current == null) {
        Text(if (checking) "Checking for updates…" else "Couldn’t check for updates.")
        if (!checking) TextButton(viewModel::checkForUpdates) { Text("Check again") }
    } else {
        key(current.tagName) { ReleaseActions(current, viewModel::downloadUpdate) }
    }
}

@Composable
private fun ReleaseActions(release: Release, download: suspend (Release) -> File) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var file by rememberSaveable { mutableStateOf<File?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun open(intent: Intent, unavailable: String) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            message = unavailable
        } catch (_: SecurityException) {
            message = "Your device blocked this action."
        }
    }

    Text(if (release.isUpdateAvailable) "Available: ${release.friendlyName.ifBlank { release.tagName }}" else "You're up to date")
    if (release.isUpdateAvailable && release.apk != null) {
        val ready = file
        if (ready == null) {
            Button(enabled = !downloading, onClick = {
                if (!downloading) {
                    downloading = true
                    message = null
                    scope.launch {
                        try {
                            file = download(release)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            message = e.localizedMessage ?: "Download failed. Try again."
                        } finally {
                            downloading = false
                        }
                    }
                }
            }) { Text(if (downloading) "Downloading update…" else "Download update") }
        } else {
            Text("Finish your ride before installing. Android will close Grupetto to update it.")
            Button(onClick = {
                message = null
                when {
                    !ready.isFile -> {
                        file = null
                        message = "The cached update was removed. Download it again."
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        !context.packageManager.canRequestPackageInstalls() -> {
                        message = "Allow installs from Grupetto, then return here and tap Install update."
                        open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                            "This device has no install-permission screen. Use OpenPelo to update.")
                    }
                    else -> {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.calibration-files", ready)
                        @Suppress("DEPRECATION")
                        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        open(intent, "This device has no package installer. Use OpenPelo to update.")
                    }
                }
            }) { Text("Install update") }
        }
    } else if (release.isUpdateAvailable) {
        Text("The APK for this release is unavailable.")
    }
    message?.let { Text(it) }
    TextButton({ open(Intent(Intent.ACTION_VIEW, release.url), "No browser is available to open the release.") }) {
        Text("View release")
    }
    if (release.notes.isNotBlank()) {
        Text("Release notes · ${release.tagName}", style = MaterialTheme.typography.subtitle2)
        Text(release.notes, fontSize = 14.sp, lineHeight = 20.sp)
    }
}
