package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UgoiraStreamingDeviceBench {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val names = List(FRAMES) { "%06d.png".format(it) }

    @Test
    fun firstFrameAndReady() = runBlocking<Unit>(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("ugoiraBench") != null)
        val root = File(context.cacheDir, "ugoira-bench-root").apply { deleteRecursively(); mkdirs() }
        val images = List(FRAMES, ::noisePng)
        LAYOUTS.forEach { layout -> writeZip(File(root, "$layout.zip"), images, sized = layout == SIZED) }
        try {
            BenchMediaServer.fromArguments(root, arguments).use { server ->
                LAYOUTS.forEach { layout -> measure(server, layout, File(root, "$layout.zip").length()) }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun measure(server: BenchMediaServer, layout: String, zipBytes: Long) {
        val directory = File(context.cacheDir, "ugoira-bench-$layout").apply { deleteRecursively() }
        val client = PixivUgoiraClient(
            credentialsProvider = BenchCredentials,
            httpClient = UnusedHttpClient,
            archiveDirectory = directory,
            metadataFetcher = { _, _ -> TextResponse(200, metadata("${server.baseUrl}/$layout.zip")) },
        )
        try {
            val started = SystemClock.elapsedRealtime()
            var firstFrameMs = -1L
            val ready = client.observeLoad("bench-$layout", UgoiraSizeBucket.VIEWER).first { result ->
                if (firstFrameMs < 0) firstFrameMs = SystemClock.elapsedRealtime() - started
                result.isFailure || result.getOrThrow().isComplete
            }.getOrThrow()
            val readyMs = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "UGOIRA_DEVICE layout=$layout zipBytes=$zipBytes firstFrameMs=$firstFrameMs readyMs=$readyMs frames=${ready.frames.size}")
            assertEquals(FRAMES, ready.frames.size)
        } finally {
            client.clearDisposableCache()
            directory.deleteRecursively()
        }
    }

    private fun metadata(zipUrl: String): String {
        val frames = names.joinToString(",", "[", "]") { """{"file":"$it","delay":60}""" }
        return """{"ugoira_metadata":{"zip_urls":{"medium":"$zipUrl"},"frames":$frames}}"""
    }

    private fun noisePng(seed: Int): ByteArray {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(FRAME_PX, FRAME_PX, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(IntArray(FRAME_PX * FRAME_PX) { random.nextInt() or OPAQUE }, 0, FRAME_PX, 0, 0, FRAME_PX, FRAME_PX)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also { bitmap.recycle() }
    }

    private fun writeZip(destination: File, images: List<ByteArray>, sized: Boolean) {
        ZipOutputStream(destination.outputStream()).use { zip ->
            images.forEachIndexed { index, bytes ->
                val entry = ZipEntry(names[index])
                if (sized) {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private object BenchCredentials : SourceCredentialsProvider {
        override suspend fun getPixivTokens() = PixivAuthTokens(accessToken = "bench", refreshToken = "bench", expiresAtEpochMs = Long.MAX_VALUE)
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object UnusedHttpClient : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("the bench serves metadata itself")
        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("the bench serves metadata itself")
    }

    private companion object {
        const val TAG = "UgoiraBench"
        const val SIZED = "sized"
        val LAYOUTS = listOf(SIZED, "descriptor")
        const val FRAMES = 60
        const val FRAME_PX = 160
        const val OPAQUE = 0xFF shl 24
    }
}
