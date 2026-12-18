package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Movie
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifHandOverTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()
    private val streamedRenderStarted = CountDownLatch(1)
    private val streamedRenderGate = CountDownLatch(1)
    private val movieRenderStarted = CountDownLatch(1)
    private val movieGate = CountDownLatch(1)

    @After
    fun releaseRenderThread() {
        streamedRenderGate.countDown()
        movieGate.countDown()
        SolidRedMovie.drawing = null
        SolidRedMovie.gate = null
    }

    @Test
    fun `until the next decoder paints, its canvas shows nothing of the previous decoder's frame, and the closed renderer's render in flight never reaches it (ADR 0238)`() {
        val streamedLane = ViewerGifLane()
        val streamed = ViewerGifFrameRenderer(4, 4, lane = streamedLane) { bitmap, frame ->
            if (frame > 0) {
                streamedRenderStarted.countDown()
                streamedRenderGate.await()
            }
            bitmap.eraseColor(if (frame == 0) Color.RED else Color.GREEN)
            frame
        }
        val movie = ViewerGifFrameRenderer(4, 4) { bitmap, _ ->
            movieRenderStarted.countDown()
            movieGate.await()
            bitmap.eraseColor(Color.BLUE)
            0
        }
        var movieShown by mutableStateOf(false)
        compose.setContent {
            Box(Modifier.size(CANVAS_DP.dp).testTag(TAG)) {
                if (movieShown) ViewerGifCanvas(movie, { 0L }, Modifier.fillMaxSize())
                else ViewerGifCanvas(streamed, { 0L }, Modifier.fillMaxSize())
            }
        }
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.RED }

        streamed.request(1)
        assertTrue(streamedRenderStarted.await(TIMEOUT_S, TimeUnit.SECONDS))
        movieShown = true
        compose.waitForIdle()
        assertTrue(centre() !in listOf(Color.RED, Color.GREEN))
        assertTrue(movieRenderStarted.await(TIMEOUT_S, TimeUnit.SECONDS))
        movieGate.countDown()
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.BLUE }

        streamedRenderGate.countDown()
        val drained = CountDownLatch(1)
        streamedLane.execute { drained.countDown() }
        assertTrue(drained.await(TIMEOUT_S, TimeUnit.SECONDS))
        compose.waitForIdle()
        assertNull(streamed.frame)
        assertEquals(Color.BLUE, centre())
    }

    @Test
    @Config(application = Application::class, shadows = [SolidRedMovie::class])
    fun `a local GIF the streaming decoder rejects shows the loading preview and spinner until the complete-file decoder paints its first frame, then removes both (ADR 0238, ADR 0336)`() {
        SolidRedMovie.decoded = 0
        SolidRedMovie.drawing = movieRenderStarted
        SolidRedMovie.gate = movieGate
        compose.mainClock.autoAdvance = false
        hostLocalGif(isActive = { true }, onReady = {}, bytes = LOCAL_GIF.copyOf().also { it[lzwStart] = ALL_BITS; it[lzwStart + 1] = ALL_BITS })
        stepUntil("the complete-file decoder never started to draw") { movieRenderStarted.count == 0L }
        repeat(SETTLE_STEPS) {
            step()
            compose.onNode(loading).assertExists()
            assertEquals(PREVIEW, corner())
        }

        movieGate.countDown()
        stepUntil("the first frame never replaced the loading preview") { centre() == Color.RED && corner() != PREVIEW }
        step()

        compose.onNode(loading).assertDoesNotExist()
        assertEquals("the page must play through the complete-file decoder", 1, SolidRedMovie.decoded)
    }

    @Test
    fun `a ready GIF reports ready again when its page becomes active (ADR 0238)`() {
        var ready = 0
        var active by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        hostLocalGif(isActive = { active }, onReady = { ready += 1 })
        stepUntil("the GIF never reported ready") { ready > 0 }
        active = false
        repeat(SETTLE_STEPS) { step() }
        assertEquals(1, ready)

        active = true
        stepUntil("the GIF did not report ready again") { ready > 1 }
        repeat(SETTLE_STEPS) { step() }

        assertEquals(2, ready)
    }

    private val lzwStart = FixtureGif(4, 2, emptyList(), globalPalette = LOCAL_PALETTE, trailer = false).encode().size + FRAME_HEADER_BYTES

    private fun hostLocalGif(isActive: () -> Boolean, onReady: () -> Unit, bytes: ByteArray = LOCAL_GIF) {
        val gif = temporary.newFile("local.gif").apply { writeBytes(bytes) }
        val events = ViewerRendererEvents.feedCard {}.copy(onReady = onReady)
        compose.setContent {
            Box(Modifier.size(CANVAS_DP.dp).testTag(TAG)) {
                ViewerGifPlayer(
                    SourceKey.PIXIV, listOf(gif.absolutePath), Modifier.fillMaxSize(),
                    controls = ViewerRendererControls.feedCard(isActive = isActive()), events = events,
                    loadingPreview = { Box(Modifier.fillMaxSize().background(ComposeColor(PREVIEW))) },
                )
            }
        }
    }

    @Test
    fun `the canvas hands a position past the Int range to its renderer whole, so the last frames of a very long GIF draw (ADR 0238)`() {
        val late = Int.MAX_VALUE + DURATION_MS
        val asked = CopyOnWriteArrayList<Long>()
        val renderer = ViewerGifFrameRenderer(4, 4, frameAt = { asked += it; if (it == late) 1 else 0 }) { bitmap, frame ->
            bitmap.eraseColor(if (frame == 0) Color.RED else Color.BLUE)
            frame
        }
        var positionMs by mutableStateOf(0L)
        compose.setContent {
            Box(Modifier.size(CANVAS_DP.dp).testTag(TAG)) { ViewerGifCanvas(renderer, { positionMs }, Modifier.fillMaxSize()) }
        }
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.RED }

        positionMs = late
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.BLUE }
        assertEquals(listOf(0L, late), asked.distinct())
    }

    private fun step() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        Thread.sleep(2L)
    }

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            step()
        }
    }

    private val loading = SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate)

    private fun centre(): Int {
        val pixels = compose.onNodeWithTag(TAG).captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2].toArgb()
    }

    private fun corner(): Int = compose.onNodeWithTag(TAG).captureToImage().toPixelMap()[1, 1].toArgb()

    private companion object {
        const val TAG = "gif"
        const val CANVAS_DP = 40
        const val TIMEOUT_S = 10L
        const val TIMEOUT_MS = 10_000L
        const val DURATION_MS = 1_000L
        const val SETTLE_STEPS = 20
        const val PREVIEW = 0xFFFF00FF.toInt()
        const val FRAME_HEADER_BYTES = 20
        const val ALL_BITS = 0xFF.toByte()
        val LOCAL_PALETTE = intArrayOf(0xFF0000, 0x0000FF)
        val LOCAL_GIF = FixtureGif(4, 2, listOf(FixtureFrame(0, 0, 4, 2, ByteArray(8))), globalPalette = LOCAL_PALETTE).encode()
    }
}

@Suppress("DEPRECATION")
@Implements(Movie::class)
class SolidRedMovie {
    @Implementation fun width() = 4

    @Implementation fun height() = 2

    @Implementation fun duration() = 100

    @Implementation fun setTime(relativeMilliseconds: Int) = true

    @Implementation fun draw(canvas: Canvas, x: Float, y: Float) {
        drawing?.countDown()
        gate?.await()
        canvas.drawColor(Color.RED)
    }

    companion object {
        var decoded = 0
        @Volatile var drawing: CountDownLatch? = null
        @Volatile var gate: CountDownLatch? = null

        @JvmStatic
        @Implementation
        fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Movie {
            decoded += 1
            return ReflectionHelpers.callConstructor(Movie::class.java, ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, 1L))
        }
    }
}
