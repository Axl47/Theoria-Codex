package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.gif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.image
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.queue
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.ViewerPlaybackMode
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifSettledReportTest {
    @get:Rule val compose = createComposeRule()

    private val cut = CountDownLatch(1)
    private val requests = AtomicInteger()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        val unfinished = solidGif(listOf(RED, GREEN), delayCentiseconds = 10)
        val replacement = solidGif(listOf(BLUE, YELLOW), delayCentiseconds = 15)
        createContext("/") { exchange ->
            exchange.use {
                val held = cut.count > 0L
                requests.incrementAndGet()
                val body = if (held) unfinished else replacement
                exchange.responseHeaders.add("Content-Type", "image/gif")
                exchange.sendResponseHeaders(200, body.size + if (held) UNSENT_BYTES else 0L)
                exchange.responseBody.write(body)
                exchange.responseBody.flush()
                var sent = 0L
                while (held && sent < UNSENT_BYTES - 1 && !cut.await(TRICKLE_MS, TimeUnit.MILLISECONDS)) {
                    exchange.responseBody.write(0)
                    exchange.responseBody.flush()
                    sent += 1
                }
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    private val ownerScope = TestScope(StandardTestDispatcher())
    private val prefetched = mutableListOf<ViewerMediaKey>()
    private val owner = testViewerOwner(
        scopeOverride = ownerScope,
        playbackModeProvider = { ViewerPlaybackMode.ONCE },
        mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
            prefetched += media.key
            ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
        },
    )
    private val durations = mutableListOf<Long>()
    private var mounted by mutableStateOf(true)

    @After
    fun stop() {
        cut.countDown()
        server.stop(0)
        ownerScope.cancel()
    }

    @Test
    fun `a Loop GIF whose download is not finished starts over after its last frame (ADR 0238)`() {
        open(loop = true)
        stepUntil("the unfinished GIF never reached its last frame") { centre() == GREEN }

        stepUntil("the unfinished GIF did not start over") { centre() == RED }

        assertStillOneOpenDownload()
    }

    @Test
    fun `only the finished download of a replaced GIF shares its length (ADR 0238)`() {
        playOutUnfinished()
        assertEquals(emptyList<Long>(), durations)

        replaceAndFinish()

        assertEquals(listOf(REPLACEMENT_MS), durations)
    }

    @Test
    fun `a GIF is not ready before its download finishes, also after its page is disposed and mounted again (ADR 0238)`() {
        playOutUnfinished()
        assertFalse(ready())

        mounted = false
        repeat(SETTLE_STEPS) { step() }
        mounted = true
        stepUntil("the remounted page never showed the unfinished GIF") { centre() in listOf(RED, GREEN) }
        repeat(SETTLE_STEPS) { step() }
        assertFalse(ready())

        replaceAndFinish()

        stepUntil("the finished replacement never became ready") { ready() }
    }

    @Test
    fun `a Play-once GIF replaced after it played out its unfinished download still plays the replacement to its end (ADR 0238)`() {
        playOutUnfinished()
        assertTrue(owner.state.value.controls.playback.playing)

        replaceAndFinish()

        stepUntil("the replacement never completed") { owner.state.value.controls.playback.completed }
        assertEquals(YELLOW, centre())
    }

    @Test
    fun `an unfinished GIF does not count as the first media shown, so the neighbour image keeps waiting for it (ADR 0238)`() {
        playOutUnfinished()
        owner.onAction(queue(mediaKeys()[1]))
        ownerScope.testScheduler.runCurrent()
        assertEquals(emptyList<ViewerMediaKey>(), prefetched)

        replaceAndFinish()

        stepUntil("the neighbour never started") { prefetched == listOf(mediaKeys()[1]) }
    }

    private fun playOutUnfinished() {
        open(loop = false)
        stepUntil("the unfinished GIF never reached its last frame") { centre() == GREEN }
        repeat(SETTLE_STEPS) { step() }
        assertEquals(GREEN, centre())
        assertStillOneOpenDownload()
    }

    private fun assertStillOneOpenDownload() {
        assertEquals("the download must still be open", 1L, cut.count)
        assertEquals("the download must not have started over", 1, requests.get())
    }

    private fun open(loop: Boolean) {
        val url = "http://127.0.0.1:${server.address.port}/${UUID.randomUUID()}.gif"
        owner.replaceSession(session("settled", listOf(post("g", media = listOf(gif("0.gif"), image("1.jpg"))))))
        ownerScope.testScheduler.runCurrent()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val ui by owner.state.collectAsState()
            val events = viewerRendererEvents(
                session = ui.session, key = mediaKeys()[0], generation = 0L, onAction = owner::onAction,
                onTimelineInteractionActiveChanged = {}, onDurationKnown = { durations += it },
            )
            val controls = ViewerRendererControls(
                isActive = true, isPlaying = ui.controls.playback.playing, showControls = false, loopPlayback = loop,
                playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
            )
            Box(Modifier.size(40.dp).testTag(TAG)) {
                if (mounted) ViewerGifPlayer(
                    SourceKey.PIXIV, listOf(url), Modifier.fillMaxSize(), controls = controls, events = events,
                    loadingPreview = { Box(Modifier.fillMaxSize().background(Color.Magenta)) },
                )
            }
        }
    }

    private fun replaceAndFinish() {
        cut.countDown()
        stepUntil("the replacement never played its last frame") { centre() == YELLOW }
        repeat(SETTLE_STEPS) { step() }
    }

    private fun mediaKeys() = owner.state.value.currentPage?.media.orEmpty().map { it.key }

    private fun ready() = checkNotNull(owner.state.value.currentMedia).ready

    private fun centre(): Int = compose.onNodeWithTag(TAG).captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2].toArgb() }

    private fun step() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        ownerScope.testScheduler.runCurrent()
        Thread.sleep(2L)
    }

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            step()
        }
    }

    private fun solidGif(colours: List<Int>, delayCentiseconds: Int) = FixtureGif(
        SIDE, SIDE,
        colours.indices.map { index -> FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() }, delayCentiseconds = delayCentiseconds) },
        globalPalette = colours.map { it and 0xFFFFFF }.toIntArray(),
    ).encode()

    private companion object {
        const val TAG = "gif"
        const val SIDE = 8
        const val UNSENT_BYTES = 200L
        const val TRICKLE_MS = 100L
        const val REPLACEMENT_MS = 300L
        const val SETTLE_STEPS = 60
        const val TIMEOUT_MS = 20_000L
        const val RED = 0xFFFF0000.toInt()
        const val GREEN = 0xFF00FF00.toInt()
        const val BLUE = 0xFF0000FF.toInt()
        const val YELLOW = 0xFFFFFF00.toInt()
    }
}
