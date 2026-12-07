package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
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
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.completionVisit
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.loopsPlayback
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.ViewerPlaybackMode
import java.net.InetSocketAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [RefusingMovie::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifPlayedThroughTest {
    @get:Rule val compose = createComposeRule()

    @Volatile private var body = ByteArray(0)
    private val requests = ConcurrentHashMap<String, AtomicInteger>()
    private var location by mutableStateOf("")
    private var shownFrame: State<*>? = null
    private val drawnAtCompletion = mutableListOf<Int?>()
    private val frameObserver = Snapshot.registerApplyObserver { changed, _ ->
        changed.filterIsInstance<State<*>>().firstOrNull { it.value is ImageBitmap }?.let { shownFrame = it }
    }
    private val fallbackReleased = CountDownLatch(1)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.use {
                val fallback = requests.getOrPut(exchange.requestURI.path) { AtomicInteger() }.getAndIncrement() > 0
                exchange.responseHeaders.add("Content-Type", "image/gif")
                exchange.sendResponseHeaders(200, if (fallback) 0L else body.size.toLong())
                if (fallback) exchange.responseBody.holdUntil { fallbackReleased.count == 0L }
                else exchange.responseBody.write(body)
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    private val ownerScope = TestScope(StandardTestDispatcher())
    private val release = CountDownLatch(1)
    private val completions = mutableListOf<ViewerAction.PlaybackCompleted>()
    private var seekJumps by mutableIntStateOf(0)
    private var clockRuns by mutableStateOf(true)

    @Before
    fun refuseEveryMovie() = RefusingMovie.reset()

    @After
    fun stop() {
        release.countDown()
        fallbackReleased.countDown()
        server.stopAndAwaitHandlers()
        frameObserver.dispose()
        ownerScope.cancel()
    }

    @Test
    fun `a streamed Play-once GIF with a damaged later frame never completes, and playback stays on for its fallback (ADR 0238)`() =
        assertNeverPlayedThrough(ViewerPlaybackMode.ONCE)

    @Test
    fun `a streamed Next-in-queue GIF with a damaged later frame never advances the queue (ADR 0238)`() =
        assertNeverPlayedThrough(ViewerPlaybackMode.NEXT)

    @Test
    fun `a streamed slideshow GIF with a damaged later frame never completes, so it neither restarts nor advances (ADR 0238)`() =
        assertNeverPlayedThrough(ViewerPlaybackMode.ONCE, slideshow = true)

    @Test
    fun `a paused seek to the end past a damaged frame drops the streamed player without completing (ADR 0238)`() {
        body = threeFrames()
        val owner = open(ViewerPlaybackMode.ONCE)
        owner.onAction(ViewerAction.TogglePlayback)
        assertPausedOnTheFirstFrame(owner)
        seekJumps += 1
        stepUntil("the paused seek to the end never drew the last frame") { centre() == BLUE }

        body = threeFrames().also { bytes -> damageSecondFrame(bytes) }
        location = url()
        stepUntil("the damaged GIF never took the page") { requests.size == 2 && centre() == RED && owner.ready() }
        assertPausedOnTheFirstFrame(owner)

        seekJumps += 1

        awaitHeldFallback(owner)
        assertFalse(owner.state.value.controls.playback.playing)
        assertEquals(emptyList<ViewerAction.PlaybackCompleted>(), completions)
    }

    @Test
    fun `a streamed Play-once GIF completes only after its main renderer publishes the last frame (ADR 0238)`() {
        body = threeFrames()
        val owner = openReadyOnFirstFrame(ViewerPlaybackMode.ONCE)
        holdRenderThread()
        clockRuns = true

        repeat(PAST_THE_END) { step() }
        assertEquals(RED, centre())
        assertEquals(emptyList<ViewerAction.PlaybackCompleted>(), completions)

        release.countDown()
        stepUntil("the GIF never completed") { completions.size == 1 }
        assertEquals("the frame published when the GIF completed", listOf<Int?>(BLUE), drawnAtCompletion)
        assertEquals(BLUE, centre())
        assertTrue(owner.state.value.controls.playback.completed)
    }

    private fun assertPausedOnTheFirstFrame(owner: ViewerViewModel) {
        stepUntil("the paused GIF never showed its first frame") { centre() == RED && owner.ready() }
        repeat(PAST_THE_END) { step() }
        assertFalse(owner.state.value.controls.playback.playing)
        assertTrue("only the seek may reach the damaged frame", owner.ready())
        assertEquals(RED, centre())
        assertEquals(emptyList<ViewerAction.PlaybackCompleted>(), completions)
    }

    private fun assertNeverPlayedThrough(mode: ViewerPlaybackMode, slideshow: Boolean = false) {
        body = threeFrames().also { bytes -> damageSecondFrame(bytes) }
        val owner = openReadyOnFirstFrame(mode, slideshow)
        holdRenderThread()
        clockRuns = true

        repeat(PAST_THE_END) { step() }
        assertTrue("the streamed player must still be shown", owner.ready())
        assertEquals("the damaged frame must not have been decoded yet", RED, centre())
        assertEquals(emptyList<ViewerAction.PlaybackCompleted>(), completions)
        val before = owner.state.value
        assertPlaybackUntouched(before, slideshow)

        release.countDown()
        awaitHeldFallback(owner)
        repeat(SETTLE_STEPS) { step() }
        assertEquals(emptyList<ViewerAction.PlaybackCompleted>(), completions)
        val after = owner.state.value
        assertPlaybackUntouched(after, slideshow)
        assertEquals("playback must not have restarted", before.controls.playback.restartRequest, after.controls.playback.restartRequest)
    }

    private fun assertPlaybackUntouched(state: ViewerUiState, slideshow: Boolean) {
        assertTrue(state.controls.playback.playing)
        assertEquals(slideshow, state.controls.slideshow)
        assertEquals(0, state.currentPage?.selectedMediaIndex)
    }

    private fun openReadyOnFirstFrame(mode: ViewerPlaybackMode, slideshow: Boolean = false): ViewerViewModel {
        clockRuns = false
        val owner = open(mode, slideshow)
        stepUntil("the GIF never showed its first frame") { centre() == RED && owner.ready() }
        return owner
    }

    private fun ViewerViewModel.ready() = checkNotNull(state.value.currentMedia).ready

    private fun awaitHeldFallback(owner: ViewerViewModel) {
        val path = URI(location).path
        stepUntil("the damaged GIF was never dropped for its fallback") { (requests[path]?.get() ?: 0) >= 2 }
        assertTrue("the stand-in Movie never refused the damaged file", RefusingMovie.offered.any { it.contentEquals(body) })
        assertFalse("the dropped player must have taken its readiness back", owner.ready())
    }

    private fun holdRenderThread() = viewerGifRenderThread().execute { release.await() }

    private fun url() = "http://127.0.0.1:${server.address.port}/${UUID.randomUUID()}.gif"

    private fun open(mode: ViewerPlaybackMode, slideshow: Boolean = false): ViewerViewModel {
        val owner = testViewerOwner(scopeOverride = ownerScope, playbackModeProvider = { mode })
        location = url()
        owner.replaceSession(session("played", listOf(post("g", media = listOf(gif("0.gif"), image("1.jpg"))))))
        ownerScope.testScheduler.runCurrent()
        if (slideshow) owner.onAction(ViewerAction.SetSlideshow(true))
        ownerScope.testScheduler.runCurrent()
        assertEquals(slideshow, owner.state.value.controls.slideshow)
        val mediaKey = checkNotNull(owner.state.value.currentMedia).key
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val ui by owner.state.collectAsState()
            val events = viewerRendererEvents(
                session = ui.session, key = mediaKey, generation = 0L, visit = { owner.state.value.completionVisit(mediaKey, 0L) },
                onAction = { action ->
                    if (action is ViewerAction.PlaybackCompleted) {
                        completions += action
                        drawnAtCompletion += (shownFrame?.value as? ImageBitmap)?.asAndroidBitmap()?.getPixel(0, 0)
                    }
                    owner.onAction(action)
                },
                onTimelineInteractionActiveChanged = {}, onDurationKnown = {},
            )
            val controls = ViewerRendererControls(
                isActive = true, isPlaying = clockRuns && ui.controls.playback.playing, showControls = false, loopPlayback = ui.loopsPlayback,
                playbackRate = 1f, restartRequest = ui.controls.playback.restartRequest, loadGeneration = 0L,
                seekJumpSerial = seekJumps, seekJumpDeltaMs = SEEK_PAST_THE_END_MS,
            )
            Box(Modifier.size(40.dp).testTag(TAG)) {
                key(location) {
                    ViewerGifPlayer(
                        SourceKey.PIXIV, listOf(location), Modifier.fillMaxSize(), controls = controls, events = events,
                        loadingPreview = { Box(Modifier.fillMaxSize().background(Color.Magenta)) },
                    )
                }
            }
        }
        return owner
    }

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

    private fun threeFrames() = FixtureGif(
        SIDE, SIDE,
        List(3) { index -> FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() }, delayCentiseconds = DELAY_CS) },
        globalPalette = intArrayOf(RED and RGB_MASK, GREEN and RGB_MASK, BLUE and RGB_MASK),
    ).encode()

    private fun damageSecondFrame(bytes: ByteArray) {
        val oneFrame = FixtureGif(
            SIDE, SIDE, listOf(FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE), delayCentiseconds = DELAY_CS)),
            globalPalette = intArrayOf(RED and RGB_MASK, GREEN and RGB_MASK, BLUE and RGB_MASK), trailer = false,
        ).encode()
        val lzwStart = oneFrame.size + FRAME_HEADER_BYTES
        bytes[lzwStart] = ALL_BITS
        bytes[lzwStart + 1] = ALL_BITS
    }

    private companion object {
        const val TAG = "gif"
        const val SIDE = 8
        const val DELAY_CS = 50
        const val FRAME_HEADER_BYTES = 20
        const val ALL_BITS: Byte = -1
        const val PAST_THE_END = 150
        const val SETTLE_STEPS = 20
        const val SEEK_PAST_THE_END_MS = 60_000L
        const val TIMEOUT_MS = 20_000L
        const val RGB_MASK = 0xFFFFFF
        const val RED = 0xFFFF0000.toInt()
        const val GREEN = 0xFF00FF00.toInt()
        const val BLUE = 0xFF0000FF.toInt()
    }
}
