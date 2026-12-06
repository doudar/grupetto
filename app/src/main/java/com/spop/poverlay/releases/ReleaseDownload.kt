package com.spop.poverlay.releases

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.gildor.coroutines.okhttp.await
import java.io.File
import java.io.IOException

private val downloadLock = Mutex()

internal suspend fun downloadReleaseApk(context: Context, client: OkHttpClient, release: Release): File =
    withContext(Dispatchers.IO) {
        val apk = requireNotNull(release.apk)
        require(release.isUpdateAvailable)
        downloadLock.withLock {
            val directory = File(context.cacheDir, "app-updates")
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Couldn’t create update folder.")
            val target = File(directory, "grupetto-${release.tagName}.apk")
            // Bound the cache and discard partial downloads left by process death.
            directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
            if (target.isFile && target.length() == apk.size) {
                try {
                    verifyUpdate(context, target, release.tagName)
                    return@withLock target
                } catch (_: IllegalArgumentException) {
                    target.delete()
                }
            }
            val partial = File(directory, "partial.apk")
            try {
                val request = Request.Builder().url(apk.url).build()
                client.newCall(request).await().use { response ->
                    if (!response.isSuccessful) throw IOException("Download failed (HTTP ${response.code}).")
                    val body = response.body ?: throw IOException("GitHub returned an empty download.")
                    body.byteStream().use { input ->
                        partial.outputStream().buffered().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var written = 0L
                            while (true) {
                                ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                written += count
                                if (written > apk.size) throw IOException("Download exceeded the published size.")
                                output.write(buffer, 0, count)
                            }
                            if (written != apk.size) throw IOException("Download was interrupted. Try again.")
                        }
                    }
                }
                verifyUpdate(context, partial, release.tagName)
                if (!partial.renameTo(target)) throw IOException("Couldn’t save the update.")
                target
            } finally {
                partial.delete()
            }
        }
    }

@Suppress("DEPRECATION") // GET_SIGNATURES also supports the older Peloton tablets.
private fun verifyUpdate(context: Context, file: File, tag: String) {
    val manager = context.packageManager
    val installed = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
    val update = manager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
    require(update != null && update.packageName == context.packageName && update.versionName == tag &&
        PackageInfoCompat.getLongVersionCode(update) > PackageInfoCompat.getLongVersionCode(installed)) {
        "This APK isn’t a newer version of Grupetto."
    }
    val signers = installed.signatures.orEmpty().toSet()
    require(signers.isNotEmpty() && update.signatures.orEmpty().toSet() == signers) {
        "This installation uses a different signing key from the official release."
    }
}
