package com.spop.poverlay.releases

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Date

class ReleaseDownloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val tag = "v99.0.0"
    private val url = "https://github.com/doudar/grupetto/releases/download/$tag/grupetto-$tag.apk"

    @Test fun incompleteAndInvalidDownloadsNeverBecomeInstallable() = runBlocking {
        val bytes = "incomplete".toByteArray()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(bytes.toResponseBody()).build()
        }.build()
        for (size in listOf(bytes.size + 1, bytes.size - 1, bytes.size)) {
            val release = Release(tag, tag, Date(), Uri.parse(url), ReleaseApk(url, size.toLong()))
            val failure = runCatching { downloadReleaseApk(context, client, release) }.exceptionOrNull()
            if (size == bytes.size) assertTrue(failure is IllegalArgumentException)
            else assertTrue(failure is IOException)
            assertFalse(File(context.cacheDir, "app-updates/grupetto-$tag.apk").exists())
            assertFalse(File(context.cacheDir, "app-updates/partial.apk").exists())
        }
    }
}
