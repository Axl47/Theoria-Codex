package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Movie
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.platform.app.InstrumentationRegistry
import coil.Coil
import coil.EventListener
import coil.ImageLoader
import coil.decode.ImageDecoderDecoder
import coil.request.ImageRequest
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.testing.captureFromDevice
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@Suppress("DEPRECATION")
class ViewerGifPlayerDeviceTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val loads = AtomicInteger()
    private val lifecycle = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }
    private var playing by mutableStateOf(true)
    private var loops by mutableStateOf(true)
    private var restarts by mutableStateOf(0L)
    private val file = File(context.cacheDir, "fallback-only.gif")

    @After
    fun stop() {
        Coil.reset()
        file.delete()
    }

    @Test
    fun theLastResortPlayerStopsAndResumesTheLoadedAnimationWithoutLoadingItAgain_adr_0238() {
        val frames = List(TOO_MANY_FRAMES) { index ->
            FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { (index % 2).toByte() }, delayCentiseconds = 10)
        }
        file.writeBytes(FixtureGif(SIDE, SIDE, frames, globalPalette = COLOURS).encode())
        val counting = object : EventListener {
            override fun onStart(request: ImageRequest) {
                loads.incrementAndGet()
            }
        }
        Coil.setImageLoader(ImageLoader.Builder(context).components { add(ImageDecoderDecoder.Factory()) }.eventListener(counting).build())
        play(loop = true)

        awaitBothColours("the last-resort player never animated")
        val loadsWhilePlaying = loads.get()
        playing = false
        compose.waitForIdle()
        SystemClock.sleep(SETTLE_MS)
        assertEquals("a paused GIF kept moving, or blanked", 1, sample().also { assertTrue("blank while paused: $it", it.all(::isFrame)) }.size)
        playing = true
        awaitBothColours("the GIF did not resume")
        assertEquals("pausing and resuming loaded the GIF again", loadsWhilePlaying, loads.get())
    }

    @Test
    fun aCompleteFilePlayOnceGifFinishesOnceAndOnItsLastFrame_adr_0238() =
        assertPlaysOnceAndRestsOnBlue(listOf(solid(0), solid(1), solid(2)), onMovie = true)

    @Test
    fun aFinalFrameWithAZeroDelayIsStillDrawnByTheCompleteFilePlayer_adr_0238() =
        assertPlaysOnceAndRestsOnBlue(listOf(solid(0), solid(1), solid(2, delayCentiseconds = 0)), onMovie = true)

    @Test
    fun aFinalFrameWithNoGraphicControlBlockIsStillDrawnByTheCompleteFilePlayer_adr_0238() =
        assertPlaysOnceAndRestsOnBlue(listOf(solid(0), solid(1), solid(2, graphicControl = false)), onMovie = true)

    @Test
    fun aSavedPlayOnceGifFinishesOnceAndOnItsLastFrame_adr_0336() =
        assertPlaysOnceAndRestsOnBlue(listOf(solid(0), solid(1), solid(2)), onMovie = false)

    @Test
    fun aSavedGifsFinalFrameWithAZeroDelayIsStillDrawn_adr_0336() =
        assertPlaysOnceAndRestsOnBlue(listOf(solid(0), solid(1), solid(2, delayCentiseconds = 0)), onMovie = false)

    @Test
    fun aSavedGifsFinalFrameWithNoGraphicControlBlockIsStillDrawn_adr_0336() =
        assertPlaysOnceAndRestsOnBlue(listOf(solid(0), solid(1), solid(2, graphicControl = false)), onMovie = false)

    @Test
    fun aSavedLoopingGifPlaysAndLoopsAtThePaceMovieGaveIt_adr_0336() {
        val bytes = FixtureGif(
            SIDE, SIDE, listOf(solid(0, delayCentiseconds = 50), solid(1, delayCentiseconds = 0), solid(2, graphicControl = false)),
            globalPalette = intArrayOf(0x00FF00, 0xFF0000, 0x0000FF),
        ).encode()
        file.writeBytes(bytes)
        val movieLoopMs = checkNotNull(decodeViewerGifMovie(bytes.copyOf())).duration().toLong()

        compose.mainClock.autoAdvance = false
        play(loop = true)
        val loopStarts = mutableListOf<Long>()
        var shown = 0
        val deadline = SystemClock.uptimeMillis() + WAIT_MS
        while (loopStarts.size < LOOPS + 1) {
            assertTrue("the saved GIF stopped looping after ${loopStarts.size} loops", SystemClock.uptimeMillis() < deadline)
            step()
            val now = centre()
            if (now == GREEN && shown != GREEN) loopStarts += compose.mainClock.currentTime
            shown = now
        }

        val loopLengths = loopStarts.zipWithNext { first, next -> next - first }
        loopLengths.forEach { assertEquals("loops took $loopLengths ms, Movie plays one in $movieLoopMs ms", movieLoopMs.toDouble(), it.toDouble(), PACE_TOLERANCE_MS) }
    }

    private fun solid(index: Int, delayCentiseconds: Int = 30, graphicControl: Boolean = true) = FixtureFrame(
        0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() },
        delayCentiseconds = delayCentiseconds, graphicControl = graphicControl,
    )

    private fun assertPlaysOnceAndRestsOnBlue(frames: List<FixtureFrame>, onMovie: Boolean) {
        val bytes = FixtureGif(SIDE, SIDE, frames, globalPalette = intArrayOf(0x00FF00, 0xFF0000, 0x0000FF)).encode()
        file.writeBytes(bytes)
        val completions = AtomicInteger()

        compose.mainClock.autoAdvance = false
        val movie = if (onMovie) ViewerGifDecoded.local(checkNotNull(decodeViewerGifMovie(bytes))) else null
        play(loop = false, movie = movie) { completions.incrementAndGet() }

        val deadline = SystemClock.uptimeMillis() + WAIT_MS
        while (completions.get() == 0) {
            assertTrue("the GIF never completed", SystemClock.uptimeMillis() < deadline)
            step()
        }
        assertEquals(0xFF0000FF.toInt(), centre())
        repeat(SETTLE_FRAMES) { step() }
        assertEquals(1, completions.get())
    }

    private fun step() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        SystemClock.sleep(FRAME_MS)
    }

    @Test
    fun aPlayOnceGifOnTheLastResortPlayerIsNotFinishedByPausingRestartingOrLoopingIt_adr_0238() {
        val frames = List(TOO_MANY_FRAMES) { index ->
            FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { (index % 2).toByte() }, delayCentiseconds = 10)
        }
        file.writeBytes(FixtureGif(SIDE, SIDE, frames, globalPalette = COLOURS).encode())
        Coil.setImageLoader(ImageLoader.Builder(context).components { add(ImageDecoderDecoder.Factory()) }.build())
        val completions = AtomicInteger()
        play(loop = false) { completions.incrementAndGet() }
        awaitBothColours("the last-resort player never animated")

        val stoppedAndResumedInOneTurn = {
            lifecycle.registry.currentState = Lifecycle.State.CREATED
            lifecycle.registry.currentState = Lifecycle.State.RESUMED
        }

        listOf({ playing = false }, { playing = true }, stoppedAndResumedInOneTurn, { restarts = 1L }, { loops = true }).forEach { change ->
            compose.runOnIdle(change)
            compose.waitForIdle()
            SystemClock.sleep(SETTLE_MS)
            assertEquals(0, completions.get())
        }
    }

    private fun play(loop: Boolean, movie: ViewerGifDecoded<Movie>? = null, onCompleted: () -> Unit = {}) = compose.also { loops = loop }.setContent {
        val controls = ViewerRendererControls(
            isActive = true, isPlaying = playing, showControls = false, loopPlayback = loops,
            playbackRate = 1f, restartRequest = restarts, loadGeneration = 0L,
        )
        val events = ViewerRendererEvents.feedCard(onDurationKnown = {}).copy(onPlaybackCompleted = onCompleted)
        CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) {
            Box(Modifier.size(100.dp).testTag(TAG)) {
                if (movie != null) {
                    ViewerGifMovie(movie, null, Modifier.fillMaxSize(), Modifier, controls, events) {}
                } else {
                    ViewerGifPlayer(SourceKey.PIXIV, listOf(file.absolutePath), Modifier.fillMaxSize(), controls = controls, events = events)
                }
            }
        }
    }

    private fun awaitBothColours(failure: String) {
        val seen = mutableSetOf<Int>()
        val deadline = SystemClock.uptimeMillis() + WAIT_MS
        while (!seen.containsAll(ARGB)) {
            assertTrue("$failure: saw ${seen.map(Integer::toHexString)}", SystemClock.uptimeMillis() < deadline)
            seen += centre()
        }
    }

    private fun sample(): Set<Int> = List(SAMPLES) { centre().also { SystemClock.sleep(SAMPLE_GAP_MS) } }.toSet()

    private fun isFrame(colour: Int) = colour in ARGB

    private fun centre(): Int = compose.onNodeWithTag(TAG).captureFromDevice().toPixelMap().let { it[it.width / 2, it.height / 2].toArgb() }

    private companion object {
        const val TAG = "gif"
        const val LOOPS = 3
        const val PACE_TOLERANCE_MS = 50.0
        const val GREEN = 0xFF00FF00.toInt()
        const val SIDE = 8
        const val TOO_MANY_FRAMES = 50_001
        const val WAIT_MS = 30_000L
        const val SETTLE_MS = 500L
        const val SETTLE_FRAMES = 60
        const val FRAME_MS = 16L
        const val SAMPLES = 8
        const val SAMPLE_GAP_MS = 70L
        val COLOURS = intArrayOf(0x00FF00, 0xFF0000)
        val ARGB = setOf(0xFF00FF00.toInt(), 0xFFFF0000.toInt())
    }
}
