package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.background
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifLateRejectionTest {
    @get:Rule val compose = createComposeRule()

    private data class Sample(val ready: Boolean, val loading: Boolean, val colour: Int, val corner: Int) {
        val waiting get() = loading && corner == PREVIEW
    }

    private val requests = ConcurrentHashMap<String, AtomicInteger>()
    private val heldReleased = CountDownLatch(1)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        val damaged = gifDamagedAt(DAMAGED_FRAME)
        createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                val count = requests.getOrPut(path) { AtomicInteger() }.incrementAndGet()
                if (path == HELD && count > GIF_MOVIE_LOAD_ATTEMPTS) heldReleased.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                if (path == DAMAGED) {
                    exchange.responseHeaders.add("Content-Type", "image/gif")
                    exchange.responseHeaders.add("ETag", "\"late-rejection\"")
                    exchange.sendResponseHeaders(HTTP_OK, damaged.size.toLong())
                    exchange.responseBody.write(damaged)
                } else {
                    exchange.sendResponseHeaders(HTTP_NOT_FOUND, -1)
                }
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    @After
    fun stopServer() {
        heldReleased.countDown()
        server.stop(0)
    }

    @Test
    fun `a GIF that reported ready after its first frame and then cannot decode a later frame shows the loading preview and spinner until the last-resort decoder paints, and is never streamed again (ADR 0238)`() {
        val samples = play(DAMAGED)

        assertOneStreamedCycleThenAStablePicture(samples)
    }

    @Test
    fun `a GIF page mounted again after a finished file was ready reports loading before it reports ready again (ADR 0238)`() {
        clockRuns = false
        host(DAMAGED, onReady = { readyEvents += true }, onLoading = { readyEvents += false })
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (true !in readyEvents && System.currentTimeMillis() < deadline) frame()
        assertEquals(listOf(false, true), readyEvents.toList())
        mounted = false
        repeat(SPINNER_CLEAR_SAMPLES) { frame() }
        readyEvents.clear()

        mounted = true
        while (true !in readyEvents && System.currentTimeMillis() < deadline) frame()

        assertEquals(listOf(false, true), readyEvents.toList())
    }

    @Test
    fun `the retry after a candidate that failed to load skips a candidate every decoder rejected, so the damaged GIF is not streamed again (ADR 0238)`() {
        val samples = play(DAMAGED, MISSING)

        assertOneStreamedCycleThenAStablePicture(samples)
        assertEquals(GIF_MOVIE_LOAD_ATTEMPTS, requests.getValue(MISSING).get())
    }

    @Test
    fun `each last-resort candidate shows the loading preview and spinner until it paints or fails, and the page then ends on the could-not-play message over the preview (ADR 0238)`() {
        host(MISSING, HELD)
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && (requests[HELD]?.get() ?: 0) <= GIF_MOVIE_LOAD_ATTEMPTS) frame()
        assertEquals(GIF_MOVIE_LOAD_ATTEMPTS + 1, requests[HELD]?.get())
        assertEquals(GIF_MOVIE_LOAD_ATTEMPTS + 1, requests.getValue(MISSING).get())

        repeat(HELD_FRAMES) {
            frame()
            assertTrue(sample().waiting)
            assertFalse(failureShown())
        }
        heldReleased.countDown()
        while (System.currentTimeMillis() < deadline && !failureShown()) frame()

        assertTrue(failureShown())
        val end = sample()
        assertFalse(end.loading)
        assertEquals(PREVIEW, end.corner)
    }

    private fun host(vararg paths: String, onReady: () -> Unit = {}, onLoading: () -> Unit = {}) {
        val events = ViewerRendererEvents.feedCard(onDurationKnown = {}).copy(onReady = onReady, onLoading = onLoading)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val controls = ViewerRendererControls(
                isActive = true, isPlaying = clockRuns, showControls = false, loopPlayback = true,
                playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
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

    private fun loadingShown() = compose.onAllNodes(loading).fetchSemanticsNodes().isNotEmpty()

    private var ready = false
    private val readyEvents = mutableListOf<Boolean>()
    private var mounted by mutableStateOf(true)
    private var clockRuns by mutableStateOf(true)

    private fun sample(): Sample {
        val pixels = compose.onNodeWithTag(TAG).captureToImage().toPixelMap()
        return Sample(ready, loadingShown(), pixels[pixels.width / 2, pixels.height / 2].toArgb(), pixels[1, 1].toArgb())
    }

    private fun failureShown() = compose.onAllNodesWithText(COULD_NOT_PLAY).fetchSemanticsNodes().isNotEmpty()

    private fun play(vararg paths: String): List<Sample> {
        ready = false
        readyEvents.clear()
        clockRuns = false
        host(
            *paths,
            onReady = { ready = true; readyEvents += true },
            onLoading = { ready = false; readyEvents += false },
        )
        val samples = mutableListOf<Sample>()
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline && Phases.of(samples)?.watched != true) {
            frame()
            samples += sample()
            if (ready) clockRuns = true
        }
        return samples
    }

    private fun assertOneStreamedCycleThenAStablePicture(samples: List<Sample>) {
        val phases = checkNotNull(Phases.of(samples)) { "never reported ready and then dropped the player: $samples" }
        val repainted = checkNotNull(phases.repainted) { "no decoder painted after the drop: $samples" }
        assertTrue("watched too briefly after the repaint: $samples", phases.watched)
        val atReady = samples[phases.ready]
        assertFalse(atReady.loading)
        assertTrue(atReady.colour in COLOURS)
        assertTrue(atReady.corner != PREVIEW)
        assertTrue("a sample before the first paint without the preview and spinner: $samples", samples.subList(0, phases.ready).all { it.waiting && it.colour == PREVIEW || it.colour in COLOURS })
        assertTrue(samples.subList(phases.ready, phases.dropped).all { !it.loading && it.corner != PREVIEW && it.colour in COLOURS.take(DAMAGED_FRAME) })
        assertTrue("a sample after the drop without the preview and spinner: $samples", samples.subList(phases.dropped, repainted).all { it.waiting && it.colour == PREVIEW })
        assertTrue("expected loading, ready, loading, ready, got $readyEvents", readyEvents.take(4) == listOf(false, true, false, true))
        assertTrue("readiness stayed true while waiting after the drop: $samples", samples.subList(phases.dropped, repainted).all { !it.ready })
        assertEquals(COLOURS[0], samples[repainted].colour)
        val after = samples.drop(repainted)
        assertTrue("the page dropped again after the repaint: $samples", after.all { it.colour in COLOURS })
        val cleared = after.indexOfFirst { !it.loading && it.corner != PREVIEW && it.ready }
        assertTrue("the preview, spinner or readiness did not settle after the repaint: $samples", cleared in 0..SPINNER_CLEAR_SAMPLES)
        assertTrue(after.drop(cleared).none { it.loading || it.corner == PREVIEW || !it.ready })
    }

    private class Phases(val ready: Int, val dropped: Int, val repainted: Int?, val watched: Boolean) {
        companion object {
            fun of(samples: List<Sample>): Phases? {
                val ready = samples.indexOfFirst { it.ready }.takeIf { it >= 0 } ?: return null
                val second = (ready until samples.size).firstOrNull { samples[it].colour == COLOURS[DAMAGED_FRAME - 1] } ?: return null
                val dropped = (second until samples.size).firstOrNull { samples[it].loading || samples[it].colour != COLOURS[DAMAGED_FRAME - 1] } ?: return null
                val repainted = (dropped until samples.size).firstOrNull { samples[it].colour in COLOURS }
                return Phases(ready, dropped, repainted, repainted != null && samples.size - repainted >= WATCH_SAMPLES)
            }
        }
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
