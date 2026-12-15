package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerControlsState
import com.theoriacodex.app.viewer.state.ViewerPlaybackMode
import com.theoriacodex.app.viewer.state.ViewerUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerFrameTest {
    @get:Rule val compose = createComposeRule()

    private val seen = mutableListOf<Boolean>()

    @Composable
    private fun ChromeReader(frame: ViewerFrame) {
        val visible = frame.chromeVisible
        SideEffect { if (seen.lastOrNull() != visible) seen += visible }
    }

    @Test fun `a chrome toggle keeps the frame and controls while their readers follow it (ADR 0166)`() {
        val post = ViewerOwnerTestData.post("a")
        val navigation = viewerPostNavigation(ViewerUiState())
        val selection = ViewerSelection(post, post.media, 0, false, emptyList())
        val screen = ViewerScreenState()
        val onAction: (ViewerAction) -> Unit = {}
        val uiState = mutableStateOf(ViewerUiState())
        val closing = mutableStateOf(false)
        val frames = mutableListOf<ViewerFrame>()
        val controls = mutableListOf<ViewerControls>()
        compose.setContent {
            val chromeVisible = rememberUpdatedState(uiState.value.controls.chromeVisible)
            val stage = remember { mutableIntStateOf(0) }
            val frame = rememberViewerFrame(uiState.value, navigation, listOf(post), selection, chromeVisible, stage, false, false, false, false, false)
            val control = rememberViewerControls(onAction, screen, false, chromeVisible, false, false, closing)
            SideEffect {
                if (frames.lastOrNull() !== frame) frames += frame
                if (controls.lastOrNull() !== control) controls += control
            }
            ChromeReader(frame)
        }

        fun update(change: (ViewerUiState) -> ViewerUiState) {
            compose.runOnIdle { uiState.value = change(uiState.value) }
            compose.waitForIdle()
        }

        update { it.copy(controls = it.controls.copy(chromeVisible = false)) }
        update { it.copy(controls = it.controls.copy(chromeVisible = true)) }
        compose.runOnIdle {
            assertEquals("what a skipping reader saw", listOf(true, false, true), seen)
            assertEquals("frames", 1, frames.size)
            assertEquals("controls", 1, controls.size)
        }
        update { it.copy(controls = it.controls.copy(locked = true)) }
        compose.runOnIdle { assertEquals("any other change builds a new frame", 2, frames.size) }
    }

    @Test fun `a Play Next video repeats in the player, and an episode does not (ADR 0281)`() {
        val post = ViewerOwnerTestData.post("a")
        val selection = ViewerSelection(post, post.media, 0, false, emptyList())
        val uiState = mutableStateOf(ViewerUiState())
        val frames = mutableListOf<ViewerFrame>()
        compose.setContent {
            val chromeVisible = rememberUpdatedState(true)
            val stage = remember { mutableIntStateOf(0) }
            val navigation = remember { viewerPostNavigation(ViewerUiState()) }
            val frame = rememberViewerFrame(uiState.value, navigation, listOf(post), selection, chromeVisible, stage, false, false, false, false, false)
            SideEffect { if (frames.lastOrNull() !== frame) frames += frame }
        }
        fun repeats(series: ViewerSeries? = null, controls: (ViewerControlsState) -> ViewerControlsState): Boolean {
            compose.runOnIdle { uiState.value = ViewerUiState(series = series).let { it.copy(controls = controls(it.controls)) } }
            compose.waitForIdle()
            return frames.last().videoRepeats
        }

        assertEquals("Play Next", true, repeats { it.copy(playbackMode = ViewerPlaybackMode.NEXT) })
        assertEquals("held", true, repeats { it.copy(playbackMode = ViewerPlaybackMode.NEXT, playNextHeld = true) })
        assertEquals("episode", false, repeats(ViewerSeries.Watching()) { it.copy(playbackMode = ViewerPlaybackMode.NEXT) })
        assertEquals("loop", true, repeats { it.copy(playbackMode = ViewerPlaybackMode.LOOP) })
        assertEquals("once", false, repeats { it.copy(playbackMode = ViewerPlaybackMode.ONCE) })
    }
}
