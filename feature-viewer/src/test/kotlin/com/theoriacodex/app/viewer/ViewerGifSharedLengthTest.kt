package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.intercept.Interceptor
import coil.request.ErrorResult
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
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
class ViewerGifSharedLengthTest {
    @get:Rule val compose = createComposeRule()

    private val reports = CopyOnWriteArrayList<Long>()
    private var playing by mutableStateOf(false)
    private var rate = 1f
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        val bodies = mapOf(DAMAGED to damagedGif(), HEALTHY to gif(HEALTHY_FRAMES), SHORT_END to shortEndGif())
        createContext("/") { exchange ->
            exchange.use {
                val body = bodies.getValue(exchange.requestURI.path)
                exchange.responseHeaders.add("Content-Type", "image/gif")
                exchange.sendResponseHeaders(HTTP_OK, body.size.toLong())
                exchange.responseBody.write(body)
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    @Before
    fun refuseTheLastResort() {
        RefusingMovie.reset()
        val context = ApplicationProvider.getApplicationContext<Application>()
        Coil.setImageLoader(
            ImageLoader.Builder(context)
                .components { add(Interceptor { chain -> ErrorResult(null, chain.request, IOException("refused")) }) }
                .build(),
        )
    }

    @After
    fun stop() {
        RefusingMovie.reset()
        Coil.reset()
        server.stopAndAwaitHandlers()
    }

    @Test
    fun `a streamed GIF shares its length only once its last frame is drawn (ADR 0238)`() {
        host(HEALTHY)
        repeat(PAUSED_STEPS) { step() }

        assertEquals(emptyList<Long>(), reports.toList())

        playing = true
        stepUntil("the healthy GIF never shared its length") { reports.isNotEmpty() }

        assertEquals(listOf(HEALTHY_FRAMES * FRAME_MS), reports.toList())
    }

    @Test
    fun `a looping GIF whose last frame is shorter than a screen frame still draws it once and shares its length (ADR 0238)`() {
        rate = 2f
        host(SHORT_END)
        playing = true

        stepUntil("the looping GIF never drew its short last frame") { reports.isNotEmpty() }
        repeat(PAUSED_STEPS) { step() }

        assertEquals(listOf(SHORT_END_LENGTH_MS), reports.toList())
    }

    @Test
    fun `a finished GIF that both decoders then reject never shares its length, and the next candidate shares its own (ADR 0238)`() {
        host(DAMAGED, HEALTHY)
        playing = true

        stepUntil("the next candidate never shared its length") { reports.isNotEmpty() }

        assertEquals(listOf(HEALTHY_FRAMES * FRAME_MS), reports.toList())
    }

    @Test
    fun `a finished GIF that both decoders then reject leaves could-not-play without a length (ADR 0238)`() {
        host(DAMAGED)
        playing = true

        stepUntil("the page never gave up") { failureShown() }

        assertEquals(emptyList<Long>(), reports.toList())
    }

    private fun host(vararg paths: String) {
        val events = ViewerRendererEvents.feedCard(onDurationKnown = { reports += it })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(CANVAS_DP.dp)) {
                ViewerGifPlayer(
                    SourceKey.PIXIV, paths.map { "http://127.0.0.1:${server.address.port}$it" }, Modifier.fillMaxSize(),
                    controls = ViewerRendererControls(
                        isActive = true, isPlaying = playing, showControls = false, loopPlayback = true,
                        playbackRate = rate, restartRequest = 0L, loadGeneration = 0L,
                    ),
                    events = events,
                )
            }
        }
    }

    private fun failureShown() = compose.onAllNodesWithText("Could not play GIF").fetchSemanticsNodes().isNotEmpty()

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            step()
        }
    }

    private fun step() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        Thread.sleep(STEP_REAL_MS)
    }

    private fun frames(count: Int) = List(count) { index ->
        FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { (index % 2).toByte() }, delayCentiseconds = FRAME_DELAY_CS)
    }

    private fun gif(count: Int, trailer: Boolean = true) =
        FixtureGif(SIDE, SIDE, frames(count), intArrayOf(0xFF0000, 0x00FF00), loopCount = 0, trailer = trailer).encode()

    private fun shortEndGif() = FixtureGif(
        SIDE, SIDE,
        List(2) { index -> FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() }, delayCentiseconds = if (index == 0) LONG_CS else SHORT_CS) },
        intArrayOf(0xFF0000, 0x00FF00), loopCount = 0,
    ).encode()

    private fun damagedGif(): ByteArray {
        val lzwStart = gif(DAMAGED_FRAME, trailer = false).size + FRAME_HEADER_BYTES
        return gif(DAMAGED_FRAMES).also { it[lzwStart] = ALL_BITS; it[lzwStart + 1] = ALL_BITS }
    }

    private companion object {
        const val DAMAGED = "/damaged.gif"
        const val HEALTHY = "/healthy.gif"
        const val SHORT_END = "/short-end.gif"
        const val LONG_CS = 14
        const val SHORT_CS = 2
        const val SHORT_END_LENGTH_MS = (LONG_CS + SHORT_CS) * 10L
        const val SIDE = 8
        const val CANVAS_DP = 40
        const val DAMAGED_FRAMES = 4
        const val DAMAGED_FRAME = 2
        const val HEALTHY_FRAMES = 6
        const val FRAME_DELAY_CS = 10
        const val FRAME_MS = 100L
        const val DAMAGED_LENGTH_MS = DAMAGED_FRAMES * FRAME_MS
        const val FRAME_HEADER_BYTES = 20
        const val ALL_BITS = 0xFF.toByte()
        const val HTTP_OK = 200
        const val TIMEOUT_MS = 20_000L
        const val STEP_REAL_MS = 2L
        const val PAUSED_STEPS = 300
    }
}
