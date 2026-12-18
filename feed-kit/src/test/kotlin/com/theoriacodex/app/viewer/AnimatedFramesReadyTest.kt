package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AnimatedFramesReadyTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun `a length that is still growing reports neither ready nor the duration until it is final, then ready again when the page becomes active (ADR 0238)`() {
        var ready = 0
        val durations = mutableListOf<Long>()
        val shown = mutableListOf<Long>()
        val duration = mutableStateOf(500L)
        val final = mutableStateOf(false)
        val active = mutableStateOf(false)
        val events = ViewerRendererEvents(
            onPlaybackCompleted = {}, onError = {}, onReady = { ready += 1 }, onPreviewFallbackReady = {}, onDurationKnown = { durations += it },
            onTogglePlayback = {}, onRestartPlayback = {}, onPlaybackIntentChanged = {}, onTimelineInteractionActiveChanged = {},
        )
        compose.setContent {
            val controls = ViewerRendererControls(
                isActive = active.value, isPlaying = false, showControls = true, loopPlayback = true,
                playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
            )
            Length(rememberAnimatedFrames(KEY, durationMs = duration.value, controls = controls, events = events, durationFinal = final.value), shown)
        }
        compose.waitForIdle()
        duration.value = 900L
        compose.waitForIdle()
        assertEquals(0, ready)
        assertEquals(emptyList<Long>(), durations)
        assertEquals("a reader of the frames did not follow the length", listOf(500L, 900L), shown)

        final.value = true
        compose.waitForIdle()
        assertEquals(1, ready)
        assertEquals(listOf(900L), durations)

        active.value = true
        compose.waitForIdle()
        assertEquals(2, ready)
    }

    @Composable
    private fun Length(frames: AnimatedFrames, shown: MutableList<Long>) {
        val length = frames.durationMs
        SideEffect { shown += length }
    }

    private companion object {
        const val KEY = "gif"
    }
}
