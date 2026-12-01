package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Color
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
import com.theoriacodex.app.testing.waitUntilSettled
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
class ViewerGifHandOverTest {
    @get:Rule val compose = createComposeRule()
    private val streamedRenderStarted = CountDownLatch(1)
    private val streamedRenderGate = CountDownLatch(1)
    private val movieRenderStarted = CountDownLatch(1)
    private val movieGate = CountDownLatch(1)

    @After
    fun releaseRenderThread() {
        streamedRenderGate.countDown()
        movieGate.countDown()
    }

    @Test
    fun `until the next decoder paints, its canvas shows nothing of the previous decoder's frame, and the closed renderer's render in flight never reaches it (ADR 0238)`() {
        val streamed = ViewerGifFrameRenderer(4, 4) { bitmap, frame ->
            if (frame > 0) {
                streamedRenderStarted.countDown()
                streamedRenderGate.await(TIMEOUT_S, TimeUnit.SECONDS)
            }
            bitmap.eraseColor(if (frame == 0) Color.RED else Color.GREEN)
            frame
        }
        val movie = ViewerGifFrameRenderer(4, 4) { bitmap, _ ->
            movieRenderStarted.countDown()
            movieGate.await(TIMEOUT_S, TimeUnit.SECONDS)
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
        streamedRenderGate.countDown()
        assertTrue(movieRenderStarted.await(TIMEOUT_S, TimeUnit.SECONDS))
        compose.waitForIdle()
        assertNull(streamed.frame)
        assertTrue(centre() !in listOf(Color.RED, Color.GREEN))

        movieGate.countDown()
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.BLUE }
    }

    @Test
    fun `the complete-file player shows the loading preview and spinner until its renderer paints its first frame, then removes both (ADR 0238)`() {
        val movie = ViewerGifFrameRenderer(4, 2) { bitmap, _ ->
            movieRenderStarted.countDown()
            movieGate.await(TIMEOUT_S, TimeUnit.SECONDS)
            bitmap.eraseColor(Color.BLUE)
            0
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(CANVAS_DP.dp).testTag(TAG)) {
                ViewerGifLoadingSlot(
                    painted = movie.painted,
                    modifier = Modifier.fillMaxSize(),
                    loadingPreview = { Box(Modifier.fillMaxSize().background(ComposeColor(PREVIEW))) },
                ) {
                    ViewerGifCompletePlayer(
                        movie, DURATION_MS, aspectRatio = 1f, Modifier.fillMaxSize(), Modifier,
                        ViewerRendererControls.feedCard(isActive = true), ViewerRendererEvents.feedCard {}, preview = {},
                    )
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        assertTrue(movieRenderStarted.await(TIMEOUT_S, TimeUnit.SECONDS))
        compose.waitForIdle()
        assertTrue(movie.frame == null)
        compose.onNode(loading).assertExists()
        assertEquals(PREVIEW, corner())

        movieGate.countDown()
        compose.waitUntilSettled(TIMEOUT_MS) { movie.frame != null }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.onNode(loading).assertDoesNotExist()
        assertTrue(centre() == Color.BLUE)
        assertNotEquals(PREVIEW, corner())
    }

    @Test
    fun `the canvas hands a position past the Int range to its renderer whole, so the last frames of a very long GIF draw (ADR 0238)`() {
        val late = Int.MAX_VALUE + DURATION_MS
        val renderer = ViewerGifFrameRenderer(4, 4, frameAt = { if (it >= late) 1 else 0 }) { bitmap, frame ->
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
        const val PREVIEW = 0xFFFF00FF.toInt()
    }
}
