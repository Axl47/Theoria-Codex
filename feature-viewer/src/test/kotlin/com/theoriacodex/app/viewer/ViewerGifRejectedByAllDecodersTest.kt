package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.ImageDecoder
import android.graphics.Movie
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.EventListener
import coil.ImageLoader
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.Options
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.media.FileBackedGifDecoder
import com.theoriacodex.app.media.UndecodableImageEviction
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.spool.SpoolGifFetcher
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [RefusingMovie::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifRejectedByAllDecodersTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val requests = AtomicInteger()
    private val earlierTimings = MediaTimings.log.snapshot().toSet()
    private val lastResortReads = CopyOnWriteArrayList<Pair<File, ByteArray>>()
    private val lastResortFailures = CopyOnWriteArrayList<Throwable>()
    private var mounted by mutableStateOf(true)
    private val repaired = FixtureGif(
        SIDE, SIDE,
        List(2) { index -> FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() }, delayCentiseconds = 10) },
        globalPalette = intArrayOf(0x00FF00, 0xFF0000),
    ).encode()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.use {
                val body = if (requests.incrementAndGet() == 1) TRUNCATED_GIF else repaired
                exchange.responseHeaders.add("Content-Type", "image/gif")
                exchange.sendResponseHeaders(HTTP_OK, body.size.toLong())
                exchange.responseBody.write(body)
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    @Before
    fun loadImagesAsTheAppDoes() {
        val diskCache = DiskCache.Builder().directory(temporary.newFolder()).maxSizeBytes(DISK_CACHE_BYTES).build()
        Coil.setImageLoader(
            ImageLoader.Builder(context)
                .components {
                    add(SpoolGifFetcher.Factory(context))
                    add(FileBackedGifDecoder.Factory())
                    add(ImageDecoderDecoder.Factory())
                }
                .diskCache(diskCache)
                .respectCacheHeaders(false)
                .eventListenerFactory(UndecodableImageEviction.factory(diskCache, ::observed))
                .build(),
        )
    }

    private fun observed(eviction: EventListener) = object : EventListener by eviction {
        override fun fetchEnd(request: ImageRequest, fetcher: Fetcher, options: Options, result: FetchResult?) {
            (result as? SourceResult)?.source?.fileOrNull()?.toFile()?.let { lastResortReads += it to it.readBytes() }
            eviction.fetchEnd(request, fetcher, options, result)
        }

        override fun onError(request: ImageRequest, result: ErrorResult) {
            lastResortFailures += result.throwable
            eviction.onError(request, result)
        }
    }

    @After
    fun stop() {
        Coil.reset()
        server.stopAndAwaitHandlers()
    }

    @Test
    fun `when the streaming decoder, a stand-in Movie and Coil all refuse a GIF, its spool file is discarded and the next load of its page downloads it once and plays it (ADR 0237, 0238)`() {
        assertNotNull("Coil's platform decoder reads no GIF here", ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(repaired))))
        RefusingMovie.offered.clear()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(100.dp).testTag(TAG)) {
                if (mounted) ViewerGifPlayer(
                    SourceKey.PIXIV, listOf("http://127.0.0.1:${server.address.port}/rejected.gif"), Modifier.fillMaxSize(),
                    controls = ViewerRendererControls(
                        isActive = true, isPlaying = true, showControls = false, loopPlayback = true,
                        playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
                    ),
                    events = ViewerRendererEvents.feedCard(onDurationKnown = {}),
                )
            }
        }
        stepUntil("the page never gave up on the rejected GIF") { failureShown() }
        val load = MediaTimings.log.snapshot().filterNot { it in earlierTimings }.map { it.event }.single { it.surface == MediaSurface.VIEWER }
        assertEquals("the streaming decoder did not reject the file", MediaStreamRejection.BEFORE_FIRST_FRAME, load.streamRejection)
        assertEquals("Movie was not asked exactly once", 1, RefusingMovie.offered.size)
        assertTrue("Movie was not given the finished file", RefusingMovie.offered.single().contentEquals(TRUNCATED_GIF))
        val (read, bytes) = lastResortReads.single()
        assertEquals("the last-resort decoder did not read a spool file", spool, read.parentFile)
        assertTrue("the last-resort decoder read other bytes", bytes.contentEquals(TRUNCATED_GIF))
        val failure = lastResortFailures.single()
        assertTrue("not an undecodable-file failure: $failure", failure is ImageDecoder.DecodeException && failure.error in UNDECODABLE)
        stepUntil("the rejected file stayed in the spool") { spoolFiles().isEmpty() }
        repeat(QUIET_FRAMES) { frame() }
        assertEquals("one download served every decoder and the discard started no other", 1, requests.get())

        mounted = false
        stepUntil("the failed page was never disposed") { !failureShown() }
        mounted = true
        val shown = mutableSetOf<Int>()
        stepUntil("the next load never played the repaired GIF") {
            shown += centre()
            shown.containsAll(listOf(Color.Green.toArgb(), Color.Red.toArgb()))
        }
        repeat(QUIET_FRAMES) { frame() }

        assertEquals("the next load downloaded the GIF exactly once", 2, requests.get())
    }

    private val spool get() = File(context.cacheDir, "media-spool")

    private fun spoolFiles(): List<File> = spool.listFiles().orEmpty().toList()

    private fun failureShown() = compose.onAllNodesWithText("Could not play GIF").fetchSemanticsNodes().isNotEmpty()

    private fun centre(): Int {
        val pixels = compose.onNodeWithTag(TAG).captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2].toArgb()
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        Thread.sleep(2L)
    }

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            frame()
        }
    }

    private companion object {
        const val TAG = "gif"
        const val SIDE = 8
        const val HTTP_OK = 200
        const val DISK_CACHE_BYTES = 4L * 1024 * 1024
        const val WAIT_MS = 20_000L
        const val QUIET_FRAMES = 100
        val UNDECODABLE = setOf(ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA, ImageDecoder.DecodeException.SOURCE_INCOMPLETE)
        val TRUNCATED_GIF = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
            0x00, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
            0x02, 0x10, 0x44, 0x01,
        )
    }
}

@Implements(Movie::class)
class RefusingMovie {
    companion object {
        val offered = CopyOnWriteArrayList<ByteArray>()

        @JvmStatic
        @Implementation
        fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Movie? {
            offered += data.copyOfRange(offset, offset + length)
            return null
        }
    }
}
