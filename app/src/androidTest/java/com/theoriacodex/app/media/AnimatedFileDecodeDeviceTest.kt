package com.theoriacodex.app.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Debug
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.drawable.ScaleDrawable
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.github.penfeizhou.animation.webp.WebPDrawable
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.media.spool.PROGRESSIVE_GIF_PARAMETER
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.app.media.spool.SpoolGifFetcher
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.app.viewer.BinaryResponse
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.TextResponse
import com.theoriacodex.app.viewer.UgoiraSizeBucket
import com.theoriacodex.app.viewer.StreamedViewerGif
import com.theoriacodex.app.viewer.ViewerGifPoster
import com.theoriacodex.app.viewer.loadStreamedViewerGif
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnimatedFileDecodeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun cachedGifWithTinyDelaysPlaysAtOneHundredMillisecondsFromItsFile_adr_0230() = runBlocking<Unit> {
        val fileBacked = gifLoader("file-backed", FileBackedGifDecoder.Factory(), ImageDecoderDecoder.Factory())
        val coilRewrite = gifLoader("coil-rewrite", ImageDecoderDecoder.Factory())
        try {
            val small = tinyDelayGif(paddingBytes = 0)
            assertEquals(GIF_PATCHED_DELAY_MS, firstFrameDelayMs(decodeCached(fileBacked.also { cacheGif(it, small) })))
            assertEquals(GIF_PATCHED_DELAY_MS, firstFrameDelayMs(decodeCached(coilRewrite.also { cacheGif(it, small) })))
            assertTrue(!cachedBytes(fileBacked).contentEquals(small))

            val large = tinyDelayGif(paddingBytes = LARGE_PADDING_BYTES)
            cacheGif(coilRewrite, large)
            val oldHeap = allocatedWhile { decodeCached(coilRewrite) }
            cacheGif(fileBacked, large)
            val newHeap = allocatedWhile { decodeCached(fileBacked) }
            Log.i(METRIC_TAG, "gif bytes=${large.size} coilRewriteAllocated=$oldHeap fileBackedAllocated=$newHeap")
            assertTrue("file-backed GIF decode allocated $newHeap bytes", newHeap < large.size / 4)
        } finally {
            fileBacked.shutdown()
            coilRewrite.shutdown()
        }
    }

    @Test
    fun feedGifThroughTheSpoolPlaysAtOneHundredMillisecondsFromTheSpoolFile_adr_0235() = runBlocking<Unit> {
        val root = File(context.cacheDir, "spool-gif-device-test").apply { deleteRecursively(); mkdirs() }
        val gif = tinyDelayGif(paddingBytes = LARGE_PADDING_BYTES)
        val name = "feed-${SystemClock.elapsedRealtimeNanos()}.gif"
        File(root, name).writeBytes(gif)
        val loader = ImageLoader.Builder(context)
            .components {
                add(SpoolGifFetcher.Factory(context))
                add(FileBackedGifDecoder.Factory())
                add(ImageDecoderDecoder.Factory())
            }
            .build()
        try {
            BenchMediaServer(root, LOOPBACK_BYTES_PER_SECOND, ttfbMs = 0L).use { server ->
                val request = ImageRequest.Builder(context).data("${server.baseUrl}/$name").allowHardware(false)
                    .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED)
                    .setParameter(PROGRESSIVE_GIF_PARAMETER, ProgressiveGif.FEED_CARD, memoryCacheKey = null)
                    .build()
                val fetched = loader.execute(request) as SuccessResult
                var again: SuccessResult? = null
                val allocated = allocatedWhile { again = loader.execute(request) as SuccessResult }
                Log.i(METRIC_TAG, "spool gif bytes=${gif.size} cachedDecodeAllocated=$allocated")

                assertEquals(DataSource.NETWORK to DataSource.DISK, fetched.dataSource to requireNotNull(again).dataSource)
                assertEquals(1, server.snapshot().getJSONObject("/$name").optInt("requests"))
                assertEquals(GIF_PATCHED_DELAY_MS, firstFrameDelayMs(requireNotNull(again).drawable.unwrap()))
                assertTrue("spool GIF decode allocated $allocated bytes", allocated < gif.size / 4)
            }
        } finally {
            loader.shutdown()
            root.deleteRecursively()
        }
    }

    @Test
    fun viewerGifPosterPaintsATransparentFirstFrameOnBlack_adr_0235() = runBlocking<Unit> {
        val poster = ViewerGifPoster(null)
        poster.offer(halfTransparentGif())
        val frame = checkNotNull(poster.frame).asAndroidBitmap()
        assertEquals(android.graphics.Color.BLACK, frame.getPixel(0, 0))
        assertEquals(android.graphics.Color.BLUE, frame.getPixel(0, GIF_SIDE - 1))
    }

    @Test
    fun viewerGifTimesOnlyItsColdDownloadAndAnimatesFromCacheWithoutAPoster_adr_0235() = runBlocking<Unit> {
        val root = File(context.cacheDir, "viewer-gif-device-test").apply { deleteRecursively(); mkdirs() }
        val name = "viewer-${SystemClock.elapsedRealtimeNanos()}.gif"
        File(root, name).writeBytes(tinyDelayGif(paddingBytes = 0))
        try {
            BenchMediaServer(root, LOOPBACK_BYTES_PER_SECOND, ttfbMs = 0L).use { server ->
                val url = "${server.baseUrl}/$name"
                val current = MutableStateFlow(true)
                val timings = MediaTimingLog()
                val coldStart = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = timings)
                val cold = playUntilLoaded(url, current, ViewerGifPoster(coldStart))
                coldStart.finish()
                val warmStart = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = timings)
                val poster = ViewerGifPoster(warmStart)
                val playing = playUntilLoaded(url, current, poster)
                warmStart.finish()
                val (coldEvent, warmEvent) = timings.snapshot().map { it.event }

                assertEquals(GIF_SIDE, checkNotNull(cold.timeline.value).width)
                assertEquals(
                    android.graphics.Color.RED to android.graphics.Color.BLUE,
                    pixelAt(playing, timeMs = 0) to pixelAt(playing, timeMs = GIF_PATCHED_DELAY_MS.toInt() + GIF_PATCHED_DELAY_MS.toInt() / 2),
                )
                assertEquals(null, poster.frame)
                assertEquals(1, server.snapshot().getJSONObject("/$name").optInt("requests"))
                assertEquals(MediaStartPath.NETWORK to MediaStartPath.CACHE, coldEvent.path to warmEvent.path)
                assertTrue("cold first byte ${coldEvent.firstByteMs}", requireNotNull(coldEvent.firstByteMs) >= 0)
                assertEquals(null, warmEvent.firstByteMs)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun animatedWebPDecodesItsFramesFromAMappedFile_adr_0230() = runBlocking<Unit> {
        val fixture = Base64.decode(instrumentation.context.assets.open("animated/two-frame.webp.b64").bufferedReader().use { it.readText() }.trim(), Base64.DEFAULT)
        val file = File(context.cacheDir, "mapped-fixture.webp").apply { writeBytes(paddedWebP(fixture, LARGE_PADDING_BYTES)) }
        val loader = ImageLoader.Builder(context).components { add(AnimatedWebPDecoder.Factory()) }.build()
        try {
            val request = ImageRequest.Builder(context).data(file).allowHardware(false)
                .memoryCachePolicy(CachePolicy.DISABLED).animatedWebPDecodeMode(AnimatedWebPDecodeMode.CONTROLLABLE).build()
            var drawable: WebPDrawable? = null
            val allocated = allocatedWhile { drawable = (loader.execute(request) as SuccessResult).drawable.unwrap() as WebPDrawable }
            val decoder = requireNotNull(drawable).frameSeqDecoder
            Log.i(METRIC_TAG, "webp bytes=${file.length()} fileBackedAllocated=$allocated")

            assertEquals(2, decoder.frameCount)
            assertEquals(listOf(WEBP_FIXTURE_FRAME_MS, WEBP_FIXTURE_FRAME_MS), List(2) { decoder.getFrame(it).frameDuration })
            assertEquals(2, decoder.getFrameBitmap(1).width)
            assertTrue("mapped WebP decode allocated $allocated bytes", allocated < file.length() / 4)
            drawable?.stop()
        } finally {
            loader.shutdown()
            file.delete()
        }
    }

    @Test
    fun fixtureUgoiraPlaysAtItsOwnFrameDelays_adr_0230() = runBlocking<Unit> {
        val directory = File(context.cacheDir, "ugoira-device-test").apply { deleteRecursively(); mkdirs() }
        val client = PixivUgoiraClient(
            credentialsProvider = FixtureCredentials,
            httpClient = UnusedHttpClient,
            archiveDirectory = directory,
            metadataFetcher = { _, _ ->
                TextResponse(200, """{"ugoira_metadata":{"zip_urls":{"medium":"https://fixture.invalid/a.zip"},"frames":[{"file":"0.png","delay":40},{"file":"1.png","delay":120}]}}""")
            },
            zipDownloader = { _, _, file ->
                writeUgoiraFixture(file)
                BinaryResponse(200)
            },
        )
        try {
            val started = SystemClock.elapsedRealtime()
            var firstFrameMs = -1L
            val playback = client.observeLoad("fixture", UgoiraSizeBucket.VIEWER).onEach {
                if (firstFrameMs < 0) firstFrameMs = SystemClock.elapsedRealtime() - started
            }.first { it.isFailure || it.getOrThrow().isComplete }.getOrThrow()
            Log.i(METRIC_TAG, "ugoira firstFrameMs=$firstFrameMs")

            assertEquals(listOf(40, 120), playback.frameDelaysMs)
            assertEquals(2, playback.frames.size)
            assertEquals(Bitmap.Config.HARDWARE, playback.frames.first().bitmap.config)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun gifLoader(name: String, vararg factories: coil.decode.Decoder.Factory): ImageLoader {
        val directory = File(context.cacheDir, "gif-device-test-$name").apply { deleteRecursively() }
        return ImageLoader.Builder(context)
            .diskCache { DiskCache.Builder().directory(directory).build() }
            .components { factories.forEach(::add) }
            .build()
    }

    private fun cacheGif(loader: ImageLoader, gif: ByteArray) {
        val cache = requireNotNull(loader.diskCache)
        cache.remove(GIF_URL)
        val editor = requireNotNull(cache.openEditor(GIF_URL))
        cache.fileSystem.sink(editor.data).buffer().use { it.write(gif) }
        editor.commit()
    }

    private suspend fun decodeCached(loader: ImageLoader): Drawable {
        val request = ImageRequest.Builder(context).data(GIF_URL).allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED).networkCachePolicy(CachePolicy.DISABLED).build()
        return (loader.execute(request) as SuccessResult).drawable.unwrap()
    }

    private fun cachedBytes(loader: ImageLoader): ByteArray {
        val cache = requireNotNull(loader.diskCache)
        return requireNotNull(cache.openSnapshot(GIF_URL)).use { snapshot -> snapshot.data.toFile().readBytes() }
    }

    private fun firstFrameDelayMs(drawable: Drawable): Long {
        val animated = drawable as AnimatedImageDrawable
        var delay = -1L
        instrumentation.runOnMainSync {
            animated.callback = object : Drawable.Callback {
                override fun invalidateDrawable(who: Drawable) = Unit
                override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
                    if (delay < 0) delay = `when` - SystemClock.uptimeMillis()
                }
                override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
            }
            animated.setBounds(0, 0, GIF_SIDE, GIF_SIDE)
            animated.start()
            animated.draw(Canvas(Bitmap.createBitmap(GIF_SIDE, GIF_SIDE, Bitmap.Config.ARGB_8888)))
            animated.stop()
        }
        return (delay + DELAY_ROUNDING_MS) / DELAY_STEP_MS * DELAY_STEP_MS
    }

    @Suppress("DEPRECATION")
    private inline fun allocatedWhile(block: () -> Unit): Long {
        Runtime.getRuntime().gc()
        Debug.resetAllCounts()
        Debug.startAllocCounting()
        try {
            block()
        } finally {
            Debug.stopAllocCounting()
        }
        return Debug.getGlobalAllocSize().toLong()
    }

    @Suppress("DEPRECATION")
    private fun pixelAt(gif: StreamedViewerGif, timeMs: Int): Int {
        val bitmap = Bitmap.createBitmap(GIF_SIDE, GIF_SIDE, Bitmap.Config.ARGB_8888)
        check(gif.draw(bitmap, gif.frameAt(timeMs.toLong()))) { "frame at $timeMs ms was not drawn" }
        return bitmap.getPixel(0, 0)
    }

    private suspend fun playUntilLoaded(url: String, current: MutableStateFlow<Boolean>, poster: ViewerGifPoster): StreamedViewerGif = coroutineScope {
        val shown = MutableStateFlow<StreamedViewerGif?>(null)
        val load = launch(Dispatchers.IO) { loadStreamedViewerGif(context, url, SourceKey.PIXIV, current, poster) { gif -> if (gif != null) shown.value = gif } }
        val gif = shown.filterNotNull().first()
        gif.timeline.first { it?.complete == true }
        while (poster.start?.hasLoaded == false) delay(POLL_MS)
        load.cancelAndJoin()
        gif
    }

    private fun tinyDelayGif(paddingBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray())
        out.writeShortLe(GIF_SIDE)
        out.writeShortLe(GIF_SIDE)
        out.write(byteArrayOf(0xF6.toByte(), 0, 0))
        repeat(GIF_PALETTE_SIZE) { index ->
            when (index) {
                0 -> out.write(byteArrayOf(-1, 0, 0))
                1 -> out.write(byteArrayOf(0, 0, -1))
                else -> out.write(byteArrayOf(0, 0, 0))
            }
        }
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(3, 1, 0, 0, 0))
        if (paddingBytes > 0) {
            out.write(byteArrayOf(0x21, 0xFE.toByte()))
            out.writeSubBlocks(ByteArray(paddingBytes) { 'x'.code.toByte() })
        }
        listOf(0, 1).forEach { color ->
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 0, 0, 0, 0))
            out.write(0x2C)
            out.writeShortLe(0)
            out.writeShortLe(0)
            out.writeShortLe(GIF_SIDE)
            out.writeShortLe(GIF_SIDE)
            out.write(0)
            out.write(GIF_MIN_CODE_SIZE)
            out.writeSubBlocks(uncompressedLzw(ByteArray(GIF_SIDE * GIF_SIDE) { color.toByte() }))
        }
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun halfTransparentGif(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GIF89a".toByteArray())
        out.writeShortLe(GIF_SIDE)
        out.writeShortLe(GIF_SIDE)
        out.write(byteArrayOf(0xF6.toByte(), 0, 0))
        repeat(GIF_PALETTE_SIZE) { index -> out.write(if (index == 1) byteArrayOf(0, 0, -1) else byteArrayOf(-1, 0, 0)) }
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 1, 0, 0, 0, 0))
        out.write(0x2C)
        out.writeShortLe(0)
        out.writeShortLe(0)
        out.writeShortLe(GIF_SIDE)
        out.writeShortLe(GIF_SIDE)
        out.write(0)
        out.write(GIF_MIN_CODE_SIZE)
        out.writeSubBlocks(uncompressedLzw(ByteArray(GIF_SIDE * GIF_SIDE) { if (it < GIF_SIDE * GIF_SIDE / 2) 0 else 1 }))
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun uncompressedLzw(pixels: ByteArray): ByteArray {
        val codes = ByteArrayOutputStream()
        pixels.toList().chunked(LZW_LITERALS_PER_CLEAR).forEach { chunk ->
            codes.write(LZW_CLEAR)
            chunk.forEach { codes.write(it.toInt()) }
        }
        codes.write(LZW_END)
        return codes.toByteArray()
    }

    private fun ByteArrayOutputStream.writeSubBlocks(data: ByteArray) {
        for (offset in data.indices step GIF_SUB_BLOCK_BYTES) {
            val size = minOf(GIF_SUB_BLOCK_BYTES, data.size - offset)
            write(size)
            write(data, offset, size)
        }
        write(0)
    }

    private fun ByteArrayOutputStream.writeShortLe(value: Int) {
        write(value and 0xFF)
        write(value shr 8 and 0xFF)
    }

    private fun paddedWebP(fixture: ByteArray, padBytes: Int): ByteArray {
        val chunk = ByteBuffer.allocate(8 + padBytes).order(ByteOrder.LITTLE_ENDIAN).put("JUNK".toByteArray()).putInt(padBytes).array()
        val padded = fixture + chunk
        ByteBuffer.wrap(padded).order(ByteOrder.LITTLE_ENDIAN).putInt(4, padded.size - 8)
        return padded
    }

    private fun writeUgoiraFixture(destination: File) {
        ZipOutputStream(destination.outputStream()).use { zip ->
            listOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()).forEachIndexed { index, color ->
                val bitmap = Bitmap.createBitmap(UGOIRA_SIDE, UGOIRA_SIDE, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                zip.putNextEntry(ZipEntry("$index.png"))
                zip.write(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray())
                zip.closeEntry()
                bitmap.recycle()
            }
        }
    }

    private tailrec fun Drawable.unwrap(): Drawable = if (this is ScaleDrawable) child.unwrap() else this

    private object FixtureCredentials : SourceCredentialsProvider {
        override suspend fun getPixivTokens() = PixivAuthTokens(accessToken = "fixture", refreshToken = "fixture", expiresAtEpochMs = Long.MAX_VALUE)
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object UnusedHttpClient : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("fixture playback never reaches the network")
        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
            error("fixture playback never reaches the network")
    }
}

private const val METRIC_TAG = "P0dMetric"
private const val GIF_URL = "https://fixture.invalid/tiny-delay.gif"
private const val GIF_SIDE = 16
private const val GIF_PALETTE_SIZE = 128
private const val GIF_MIN_CODE_SIZE = 7
private const val LZW_CLEAR = 128
private const val LZW_END = 129
private const val LZW_LITERALS_PER_CLEAR = 120
private const val GIF_SUB_BLOCK_BYTES = 255
private const val GIF_PATCHED_DELAY_MS = 100L
private const val POLL_MS = 5L
private const val DELAY_STEP_MS = 10L
private const val DELAY_ROUNDING_MS = 5L
private const val LARGE_PADDING_BYTES = 24 * 1024 * 1024
private const val LOOPBACK_BYTES_PER_SECOND = 512L * 1024 * 1024
private const val WEBP_FIXTURE_FRAME_MS = 120
private const val UGOIRA_SIDE = 64
