package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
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
    private val movieGate = CountDownLatch(1)

    @After
    fun releaseRenderThread() {
        streamedRenderGate.countDown()
        movieGate.countDown()
    }

    @Test
    fun `until the next decoder paints, its canvas shows the displayed frame of the same candidate and transfer, untouched by the closed renderer's render in flight (ADR 0238)`() {
        val display = ViewerGifDisplay(null)
        val source = ViewerGifSource(1L, 1L)
        val swap = handOver(display, streamedSource = source, movieSource = source)

        swap.streamed.request(1)
        assertTrue(streamedRenderStarted.await(TIMEOUT_S, TimeUnit.SECONDS))
        swap.showMovie()
        assertEquals(Color.RED, centre())
        streamedRenderGate.countDown()
        repeat(SETTLE_PASSES) { compose.waitForIdle(); Thread.sleep(SETTLE_MS) }
        assertEquals(Color.RED, centre())
        assertEquals(Color.RED, display.frameFor(source)?.asAndroidBitmap()?.getPixel(0, 0))

        movieGate.countDown()
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.BLUE }
    }

    @Test
    fun `a decoder from another candidate or transfer shows nothing of the superseded frame before its own first paint (ADR 0238)`() {
        val display = ViewerGifDisplay(null)
        listOf(ViewerGifSource(1L, 2L), ViewerGifSource(2L, 1L)).forEach { other -> assertEquals(null, display.frameFor(other)) }
        val swap = handOver(display, streamedSource = ViewerGifSource(1L, 1L), movieSource = ViewerGifSource(2L, 1L))

        swap.showMovie()

        assertNotEquals(Color.RED, centre())
        movieGate.countDown()
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.BLUE }
    }

    private class Swap(val streamed: ViewerGifFrameRenderer, val showMovie: () -> Unit)

    private fun handOver(display: ViewerGifDisplay, streamedSource: ViewerGifSource, movieSource: ViewerGifSource): Swap {
        val streamed = ViewerGifFrameRenderer(4, 4, display, streamedSource) { bitmap, frame ->
            if (frame > 0) {
                streamedRenderStarted.countDown()
                streamedRenderGate.await(TIMEOUT_S, TimeUnit.SECONDS)
            }
            bitmap.eraseColor(if (frame == 0) Color.RED else Color.GREEN)
            true
        }
        val movie = ViewerGifFrameRenderer(4, 4, display, movieSource) { bitmap, _ ->
            movieGate.await(TIMEOUT_S, TimeUnit.SECONDS)
            bitmap.eraseColor(Color.BLUE)
            true
        }
        var movieShown by mutableStateOf(false)
        compose.setContent {
            Box(Modifier.size(CANVAS_DP.dp).testTag(TAG)) {
                if (movieShown) ViewerGifCanvas(movie, { 0L }, Modifier.fillMaxSize(), display, movieSource)
                else ViewerGifCanvas(streamed, { 0L }, Modifier.fillMaxSize(), display, streamedSource)
            }
        }
        compose.waitUntilSettled(TIMEOUT_MS) { centre() == Color.RED }
        return Swap(streamed) {
            movieShown = true
            compose.waitForIdle()
        }
    }

    private fun centre(): Int {
        val pixels = compose.onNodeWithTag(TAG).captureToImage().toPixelMap()
        return pixels[pixels.width / 2, pixels.height / 2].toArgb()
    }

    private companion object {
        const val TAG = "gif"
        const val CANVAS_DP = 40
        const val TIMEOUT_S = 10L
        const val TIMEOUT_MS = 10_000L
        const val SETTLE_PASSES = 20
        const val SETTLE_MS = 5L
    }
}
