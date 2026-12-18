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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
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
class ViewerGifCompleteLastFrameTest {
    @get:Rule val compose = createComposeRule()

    private val lane = ViewerGifLane()
    private val renderer = ViewerGifFrameRenderer(8, 8, lane = lane) { bitmap, positionMs ->
        bitmap.eraseColor(if (positionMs < DURATION_MS - LAST_FRAME_MS) Color.RED else Color.BLUE)
        0
    }
    private val release = CountDownLatch(1)
    private val drawnAtCompletion = mutableListOf<Int?>()
    private var playing by mutableStateOf(false)

    @After
    fun releaseLane() = release.countDown()

    @Test
    fun `a complete-file Play-once GIF completes only after its last frame is drawn (ADR 0238)`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(40.dp)) {
                ViewerGifCompletePlayer(
                    renderer, DURATION_MS, aspectRatio = 1f, Modifier.fillMaxSize(), Modifier,
                    controls = ViewerRendererControls(
                        isActive = true, isPlaying = playing, showControls = false, loopPlayback = false,
                        playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
                    ),
                    events = ViewerRendererEvents.feedCard(onDurationKnown = {}).copy(
                        onPlaybackCompleted = { drawnAtCompletion += renderer.frame?.asAndroidBitmap()?.getPixel(0, 0) },
                    ),
                    preview = {},
                )
            }
        }
        stepUntil("the first frame was never drawn") { renderer.painted }
        lane.execute { release.await() }
        playing = true

        repeat(PAST_THE_END) { step() }
        assertEquals(emptyList<Int?>(), drawnAtCompletion)

        release.countDown()
        stepUntil("the GIF never completed") { drawnAtCompletion.isNotEmpty() }
        repeat(PAST_THE_END) { step() }
        assertEquals("the frame on screen when the GIF completed, once", listOf<Int?>(Color.BLUE), drawnAtCompletion)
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

    private companion object {
        const val DURATION_MS = 500L
        const val LAST_FRAME_MS = 100L
        const val PAST_THE_END = 100
        const val TIMEOUT_MS = 20_000L
    }
}
