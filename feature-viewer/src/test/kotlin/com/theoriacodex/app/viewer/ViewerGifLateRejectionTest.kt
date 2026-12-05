package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.domain.model.SourceKey
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [RefusingMovie::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifLateRejectionTest {
    @get:Rule val compose = createComposeRule()

    private data class Sample(val ready: Boolean, val loading: Boolean, val colour: Int, val corner: Int) {
        val waiting get() = !ready && loading && corner == PREVIEW && colour == PREVIEW
        val painted get() = ready && !loading && corner != PREVIEW
    }

    private val players = ObservedGifPlayers()
    private val firstDraw = CountDownLatch(1)
    private val requests = ConcurrentHashMap<String, AtomicInteger>()
    private val released = ConcurrentHashMap.newKeySet<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        val damaged = gifDamagedAt(DAMAGED_FRAME)
        createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                val count = requests.getOrPut(path) { AtomicInteger() }.incrementAndGet()
                val held = path != MISSING && count > if (path == DAMAGED) 1 else GIF_MOVIE_LOAD_ATTEMPTS
                if (path == DAMAGED) {
                    exchange.responseHeaders.add("Content-Type", "image/gif")
                    exchange.responseHeaders.add("ETag", "\"late-rejection\"")
                    exchange.sendResponseHeaders(HTTP_OK, if (held) 0L else damaged.size.toLong())
                    if (held) exchange.responseBody.holdBeforeFirstFrame(damaged) { path in released }
                    else exchange.responseBody.write(damaged)
                } else if (held) {
                    exchange.sendResponseHeaders(HTTP_OK, 0L)
                    exchange.responseBody.holdUntil { path in released }
                } else {
                    exchange.sendResponseHeaders(HTTP_NOT_FOUND, -1)
                }
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    @Before
    fun refuseEveryMovie() = RefusingMovie.reset()

    @After
    fun stopServer() {
        RefusingMovie.reset()
        firstDraw.countDown()
        released += listOf(DAMAGED, HELD, HELD_NEXT)
        server.stopAndAwaitHandlers()
        players.dispose()
    }

    @Test
    fun `a GIF that reported ready after its first frame and then cannot decode a later frame shows the loading preview and spinner until the last-resort decoder paints, and is never streamed again (ADR 0238)`() {
        playIntoTheDamagedFrame(DAMAGED)

        assertTheLastResortDecoderTakesOver()
    }

    @Test
    fun `a GIF page mounted again after a finished file was ready reports loading before it reports ready again (ADR 0238)`() {
        clockRuns = false
        host(DAMAGED)
        stepUntil("the GIF was never ready") { true in readyEvents }
        assertEquals(listOf(false, true), readyEvents.toList())
        mounted = false
        repeat(SPINNER_CLEAR_SAMPLES) { frame() }
        readyEvents.clear()

        mounted = true
        stepUntil("the GIF was never ready again") { true in readyEvents }

        assertEquals(listOf(false, true), readyEvents.toList())
    }

    @Test
    fun `the retry after a candidate that failed to load skips a candidate every decoder rejected, so the damaged GIF is not streamed again (ADR 0238)`() {
        playIntoTheDamagedFrame(DAMAGED, MISSING)

        assertTheLastResortDecoderTakesOver()
        assertEquals(GIF_MOVIE_LOAD_ATTEMPTS, requests.getValue(MISSING).get())
    }

    @Test
    fun `each last-resort candidate shows the loading preview and spinner until it fails, and the page then ends on the could-not-play message over the preview (ADR 0238)`() {
        host(HELD, HELD_NEXT)

        stepUntil("the first candidate was never tried as a last resort") { asked(HELD) > GIF_MOVIE_LOAD_ATTEMPTS }
        assertWaitingForTheHeldCandidate {
            assertEquals("the next candidate was tried before the first failed", GIF_MOVIE_LOAD_ATTEMPTS, asked(HELD_NEXT))
        }
        released += HELD
        stepUntil("the failed candidate never gave way to the next") { asked(HELD_NEXT) > GIF_MOVIE_LOAD_ATTEMPTS }
        assertWaitingForTheHeldCandidate()
        released += HELD_NEXT
        stepUntil("the page never gave up") { failureShown() }

        val end = sample()
        assertFalse(end.loading)
        assertEquals(PREVIEW, end.corner)
    }

    private fun host(vararg paths: String) {
        val events = ViewerRendererEvents.feedCard(onDurationKnown = {}).copy(
            onReady = { ready = true; readyEvents += true },
            onLoading = { ready = false; readyEvents += false },
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val controls = ViewerRendererControls(
                isActive = true, isPlaying = clockRuns, showControls = false, loopPlayback = true,
                playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
                seekJumpSerial = seekJumps, seekJumpDeltaMs = FRAME_DELAY_CS * MS_PER_CENTISECOND,
            )
            Box(Modifier.size(CANVAS_DP.dp).testTag(TAG)) {
                if (mounted) ViewerGifPlayer(
                    SourceKey.PIXIV, paths.map { "http://127.0.0.1:${server.address.port}$it" },
                    Modifier.fillMaxSize(), controls = controls, events = events,
                    loadingPreview = { Box(Modifier.fillMaxSize().background(Color(PREVIEW))) },
                )
            }
        }
    }

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        Thread.sleep(STEP_REAL_MS)
    }

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            frame()
        }
    }

    private fun loadingShown() = compose.onAllNodes(loading).fetchSemanticsNodes().isNotEmpty()

    private var ready = false
    private val readyEvents = mutableListOf<Boolean>()
    private var mounted by mutableStateOf(true)
    private var clockRuns by mutableStateOf(true)
    private var seekJumps by mutableIntStateOf(0)

    private fun sample(): Sample {
        val pixels = compose.onNodeWithTag(TAG).captureToImage().toPixelMap()
        return Sample(ready, loadingShown(), pixels[pixels.width / 2, pixels.height / 2].toArgb(), pixels[1, 1].toArgb())
    }

    private fun failureShown() = compose.onAllNodesWithText(COULD_NOT_PLAY).fetchSemanticsNodes().isNotEmpty()

    private fun asked(path: String) = requests[path]?.get() ?: 0

    private fun playIntoTheDamagedFrame(vararg paths: String) {
        clockRuns = false
        viewerGifRenderThread().execute { firstDraw.await() }
        host(*paths)
        stepUntil("the damaged GIF never finished downloading") { players.alive().any { it.timeline.value?.settled == true } }
        repeat(HELD_FRAMES) {
            frame()
            val unpainted = sample()
            assertTrue("not waiting before the first frame was drawn: $unpainted", unpainted.waiting)
        }
        assertEquals("ready before the first frame was drawn", listOf(false), readyEvents.toList())
        firstDraw.countDown()
        stepUntil("the first frame was never ready") { sample().let { it.painted && it.colour == COLOURS[0] } }
        seekJumps += 1
        stepUntil("the last good frame was never drawn") { sample().colour == COLOURS[DAMAGED_FRAME - 1] }
        assertTrue(sample().painted)
        val movieGate = CountDownLatch(1)
        RefusingMovie.gate = movieGate
        seekJumps += 1
        val dropping = mutableListOf<Sample>()
        stepUntil("the complete-file decoder was never asked for the GIF") {
            dropping += sample()
            RefusingMovie.offered.isNotEmpty()
        }
        assertTrue("the complete-file decoder was given other bytes", RefusingMovie.offered.single().contentEquals(gifDamagedAt(DAMAGED_FRAME)))
        stepUntil("the dropped player never gave way to the preview and spinner") {
            dropping += sample()
            dropping.last().waiting
        }
        assertEquals("the last-resort decoder started before the dropped canvas was sampled", 1, asked(DAMAGED))
        movieGate.countDown()
        stepUntil("the last-resort decoder was never asked for the GIF") {
            dropping += sample()
            asked(DAMAGED) >= 2
        }
        assertTrue(
            "a sample after the drop without the preview and spinner: $dropping",
            dropping.dropWhile { !it.loading && it.colour == COLOURS[DAMAGED_FRAME - 1] }.all { it.waiting },
        )
    }

    private fun assertWaitingForTheHeldCandidate(meanwhile: () -> Unit = {}) = repeat(HELD_FRAMES) {
        frame()
        val sample = sample()
        assertTrue("not waiting under the preview and spinner: $sample", sample.waiting)
        assertFalse(failureShown())
        meanwhile()
    }

    private fun assertTheLastResortDecoderTakesOver() {
        assertWaitingForTheHeldCandidate()
        assertEquals(listOf(false, true, false), readyEvents.toList())
        released += DAMAGED
        stepUntil("the last-resort decoder never painted") { sample().colour == COLOURS[0] }
        repeat(SPINNER_CLEAR_SAMPLES) { frame() }
        repeat(WATCH_SAMPLES) {
            frame()
            val sample = sample()
            assertTrue("the page did not stay on the last-resort picture: $sample", sample.painted && sample.colour == COLOURS[0])
        }
        assertEquals(listOf(false, true, false, true), readyEvents.toList())
        assertEquals(2, asked(DAMAGED))
        assertEquals("the complete-file decoder was asked again", 1, RefusingMovie.offered.size)
    }

    private val loading = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)

    private fun gifDamagedAt(frame: Int): ByteArray {
        val frames = List(FRAMES) { index ->
            FixtureFrame(0, 0, WIDTH, HEIGHT, ByteArray(WIDTH * HEIGHT) { index.toByte() }, delayCentiseconds = FRAME_DELAY_CS)
        }
        val palette = COLOURS.map { it and RGB_MASK }.toIntArray()
        fun gif(frames: List<FixtureFrame>, trailer: Boolean) = FixtureGif(WIDTH, HEIGHT, frames, palette, loopCount = 0, trailer = trailer).encode()
        val lzwStart = gif(frames.take(frame), trailer = false).size + FRAME_HEADER_BYTES
        return gif(frames, trailer = true).also { it[lzwStart] = ALL_BITS; it[lzwStart + 1] = ALL_BITS }
    }

    private companion object {
        const val TAG = "gif"
        const val CANVAS_DP = 40
        const val WIDTH = 32
        const val HEIGHT = 24
        const val FRAMES = 4
        const val DAMAGED_FRAME = 2
        const val FRAME_DELAY_CS = 10
        const val FRAME_HEADER_BYTES = 20
        const val ALL_BITS = 0xFF.toByte()
        const val RGB_MASK = 0xFFFFFF
        const val HTTP_OK = 200
        const val HTTP_NOT_FOUND = 404
        const val DAMAGED = "/damaged.gif"
        const val MISSING = "/missing.gif"
        const val HELD = "/held.gif"
        const val HELD_NEXT = "/held-next.gif"
        const val MS_PER_CENTISECOND = 10L
        const val HELD_FRAMES = 20
        const val COULD_NOT_PLAY = "Could not play GIF"
        const val WATCH_SAMPLES = 90
        const val SPINNER_CLEAR_SAMPLES = 2
        const val TIMEOUT_MS = 20_000L
        const val STEP_REAL_MS = 2L
        const val PREVIEW = 0xFFFF00FF.toInt()
        val COLOURS = listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFF00.toInt())
    }
}
