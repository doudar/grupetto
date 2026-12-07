package com.spop.poverlay.releases

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import ru.gildor.coroutines.okhttp.await
import java.text.SimpleDateFormat
import java.util.*

class ReleaseChecker(
    private val client: OkHttpClient = OkHttpClient.Builder().followSslRedirects(false).build()
) {
    companion object {
        const val GithubHeaderVersion = "2022-11-28"
        const val GithubHeaderAccept = "application/vnd.github+json"

        const val ReleaseEndpoint = "https://api.github.com/repos/doudar/grupetto/releases"
    }

    suspend fun getLatestRelease(): Result<Release?> {
        val request = Request.Builder().apply {
            url(ReleaseEndpoint)
            addHeader("X-GitHub-Api-Version", GithubHeaderVersion)
            addHeader("Accept", GithubHeaderAccept)
        }.build()
        try {
            client.newCall(request).await().use { response ->
                check(response.isSuccessful) { "GitHub returned HTTP ${response.code}" }
                val json = checkNotNull(response.body).string()
                return Result.success(getLatestReleaseFromApiResponse(json))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(Exception("failed to parse response from github", e))
        }

    }

    private fun getLatestReleaseFromApiResponse(responseString: String): Release? {
        var latestRelease: Release? = null

        val responseArray = JSONArray(responseString)
        val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        for (i in 0 until responseArray.length()) {
            val release = responseArray.getJSONObject(i)
            if (release.has("draft") && release.getBoolean("draft")) {
                continue
            }
            if (release.has("prerelease") && release.getBoolean("prerelease")) {
                continue
            }
            // Github Published At is more accurate than Created At
            val releaseDate =
                dateFormat.parse(release.getString("published_at"))
                    ?: continue

            if (latestRelease == null
                || releaseDate.after(latestRelease.createdAt)
            ) {
                val tag = release.getString("tag_name").trim()
                val assets = release.optJSONArray("assets") ?: JSONArray()
                val apk = (0 until assets.length()).firstNotNullOfOrNull { index ->
                    val asset = assets.optJSONObject(index) ?: return@firstNotNullOfOrNull null
                    officialReleaseApk(tag, asset.optString("name"), asset.optString("browser_download_url"),
                        asset.optLong("size"))
                }
                latestRelease = Release(
                    tagName = tag,
                    friendlyName = release.getString("name").trim(),
                    createdAt = releaseDate,
                    url = Uri.parse(release.getString("html_url")),
                    apk = apk,
                    notes = releaseNotes(release.opt("body") as? String),
                )
            }
        }
        return latestRelease
    }

    suspend fun downloadUpdate(context: Context, release: Release) =
        downloadReleaseApk(context, client, release)

}
