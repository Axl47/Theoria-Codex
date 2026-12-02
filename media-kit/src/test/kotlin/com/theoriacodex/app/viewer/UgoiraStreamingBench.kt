package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import com.theoriacodex.app.media.spool.ScriptedMediaHost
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
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UgoiraStreamingBench {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val names = List(FRAMES) { "%06d.png".format(it) }
    private val frames = names.joinToString(",", "[", "]") { """{"file":"$it","delay":60}""" }

    @Test
    fun firstFrameAndReady() = runBlocking(Dispatchers.IO) {
        assumeTrue(System.getenv("UGOIRA_BENCH") != null)
        val images = names.mapIndexed { index, _ -> noisePng(index) }
        listOf(true, false).forEach { sized ->
            val zip = zip(images, sized)
            repeat(RUNS) { run ->
                val host = ScriptedMediaHost(zip, bytesPerSecond = BYTES_PER_SECOND)
                val client = client(host)
                val started = System.nanoTime()
                var firstMs = -1L
                val ready = client.observeLoad("bench-$run", UgoiraSizeBucket.CARD)
                    .first { result ->
                        if (firstMs < 0) firstMs = elapsedMs(started)
                        result.isFailure || result.getOrThrow().isComplete
                    }.getOrThrow()
                println(
                    "UGOIRA_BENCH layout=${if (sized) "sized" else "descriptor"} run=$run zipBytes=${zip.size} " +
                        "firstFrameMs=$firstMs readyMs=${elapsedMs(started)} frames=${ready.frames.size}",
                )
            }
        }
    }

    @Test
    fun neighbourPromotion() = runBlocking(Dispatchers.IO) {
        assumeTrue(System.getenv("UGOIRA_BENCH") != null)
        val zip = zip(names.mapIndexed { index, _ -> noisePng(index) }, sized = true)
        repeat(RUNS) { run ->
            val host = ScriptedMediaHost(zip, bytesPerSecond = BYTES_PER_SECOND)
            val client = client(host)
            val traffic = List(TRAFFIC) { index -> launch { client.warmArchive("traffic-$run-$index") } }
            delay(TRAFFIC_HEAD_START_MS)
            val neighbour = async { client.warmArchive("neighbour-$run") }
            delay(TRAFFIC_HEAD_START_MS)
            val promoted = System.nanoTime()
            val shown = client.load("neighbour-$run", UgoiraSizeBucket.VIEWER).getOrThrow()
            println("UGOIRA_BENCH promotion run=$run promotedToReadyMs=${elapsedMs(promoted)} frames=${shown.frames.size}")
            neighbour.cancel()
            traffic.forEach { it.cancel() }
        }
    }

    private fun client(host: ScriptedMediaHost) = PixivUgoiraClient(
        credentialsProvider = BenchCredentials,
        httpClient = BenchHttpClient,
        archiveDirectory = temporaryFolder.newFolder(),
        metadataFetcher = { postId, _ ->
            TextResponse(200, """{"ugoira_metadata":{"zip_urls":{"medium":"https://bench.test/$postId.zip"},"frames":$frames}}""")
        },
        downloadClient = host.client,
    )

    private fun elapsedMs(since: Long) = (System.nanoTime() - since) / 1_000_000

    private fun noisePng(seed: Int): ByteArray {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(FRAME_PX, FRAME_PX, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(IntArray(FRAME_PX * FRAME_PX) { random.nextInt() or OPAQUE }, 0, FRAME_PX, 0, 0, FRAME_PX, FRAME_PX)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun zip(images: List<ByteArray>, sized: Boolean): ByteArray = ByteArrayOutputStream().also { sink ->
        ZipOutputStream(sink).use { zip ->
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
    }.toByteArray()

    private object BenchCredentials : SourceCredentialsProvider {
        override suspend fun getPixivTokens() = PixivAuthTokens("bench", "bench", Long.MAX_VALUE)
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object BenchHttpClient : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse = error("unused")
        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse = error("unused")
    }

    private companion object {
        const val FRAMES = 60
        const val FRAME_PX = 96
        const val OPAQUE = 0xFF shl 24
        const val BYTES_PER_SECOND = 2_000_000L
        const val RUNS = 3
        const val TRAFFIC = 3
        const val TRAFFIC_HEAD_START_MS = 200L
    }
}
