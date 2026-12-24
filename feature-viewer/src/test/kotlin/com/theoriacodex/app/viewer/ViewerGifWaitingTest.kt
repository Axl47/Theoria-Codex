package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.domain.model.SourceKey
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.After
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
class ViewerGifWaitingTest {
    @get:Rule val compose = createComposeRule()

    private val players = ObservedGifPlayers()
    private val rest = CountDownLatch(1)
    private var body = ByteArray(0)
    private var sentFirst = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.use {
                exchange.responseHeaders.add("Content-Type", "image/gif")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.write(body, 0, sentFirst)
                exchange.responseBody.flush()
                rest.await()
                exchange.responseBody.write(body, sentFirst, body.size - sentFirst)
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    @After
    fun stop() {
        rest.countDown()
        server.stopAndAwaitHandlers()
        players.dispose()
    }

    @Test
    fun `the spinner shows while playback waits for more of the GIF, not while it moves (ADR 0238)`() {
        body = gif(width = 8, height = 8, frames = 40)
        sentFirst = body.size / 2
        open()
        stepUntil("the GIF never moved without the spinner") { playheadMs() > 100L && !waiting() }

        stepUntil("no spinner when playback ran out of frames") { waiting() }
        assertTrue(checkNotNull(player()?.timeline?.value).stalled(playheadMs(), playing = true))

        rest.countDown()
        stepUntil("the spinner stayed after the rest arrived") { !waiting() }
    }

    @Test
    fun `a GIF with a canvas of 9,7 million pixels plays in the streamed player and has a timeline (ADR 0231)`() {
        body = gif(width = 2_618, height = 3_705, frames = 6)
        sentFirst = body.size
        rest.countDown()
        open()

        stepUntil("the GIF has no timeline") { compose.onAllNodes(hasTestTag("viewer-timeline-track")).fetchSemanticsNodes().isNotEmpty() }
        stepUntil("the streamed player never moved") { playheadMs() > 100L }
    }

    private fun open() {
        compose.mainClock.autoAdvance = false
        val url = "http://127.0.0.1:${server.address.port}/${UUID.randomUUID()}.gif"
        val controls = ViewerRendererControls(
            isActive = true, isPlaying = true, showControls = true, loopPlayback = true,
            playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
        )
        val events = ViewerRendererEvents.feedCard(onDurationKnown = {})
        compose.setContent { ViewerGifPlayer(SourceKey.PIXIV, listOf(url), Modifier.size(120.dp), controls = controls, events = events) }
    }

    private fun player(): StreamedViewerGif? = if (players.size == 0) null else players.first()

    private fun playheadMs(): Long = player()?.playheadMs ?: 0L

    private fun waiting(): Boolean = compose
        .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))
        .fetchSemanticsNodes().isNotEmpty()

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            Thread.sleep(2L)
        }
    }

    private fun gif(width: Int, height: Int, frames: Int) = FixtureGif(
        width, height,
        List(frames) { index -> FixtureFrame(0, 0, 8, 8, ByteArray(64) { (index % 2).toByte() }, delayCentiseconds = 10) },
        globalPalette = intArrayOf(0xFF0000, 0x00FF00),
    ).encode()

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
