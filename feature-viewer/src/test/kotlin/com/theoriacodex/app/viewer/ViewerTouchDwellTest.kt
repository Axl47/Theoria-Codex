package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerPlaybackMode
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerTouchDwellTest {
    @get:Rule val compose = createComposeRule()
    private val restarts = CopyOnWriteArrayList<Boolean>()

    @Test fun `a finger going down restarts the dwell once, and letting go restarts it once more (ADR 0217)`() {
        render()
        restarts.clear()

        compose.onRoot().performTouchInput { down(center) }
        settle()
        assertEquals(listOf(true), restarts.toList())

        compose.onRoot().performTouchInput { up() }
        settle()
        assertEquals(listOf(true, false), restarts.toList())
    }

    private fun settle() = repeat(3) { compose.mainClock.advanceTimeByFrame() }

    private fun render() {
        val launch = ViewerSession(listOf(testPost(sourcePostId = "still")), ViewerLaunchContext("q", 0, ViewerStreamSource.SEARCH, 0), sessionId = "touch")
        val initial = reduceViewerState(ViewerUiState.Empty, launch.toReplaceViewerSessionAction()).state
        val state = mutableStateOf(reduceViewerState(initial, ViewerAction.SetPlaybackMode(ViewerPlaybackMode.NEXT)).state)
        val host = ViewerScreenHost(onAction = { action ->
            if (action is ViewerAction.RestartDwell) restarts += action.interacting
            state.value = reduceViewerState(state.value, action).state
        })
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme { ViewerScreen(uiState = state.value, host = host, config = ViewerScreenConfig(playbackMode = ViewerPlaybackMode.NEXT)) }
        }
        compose.mainClock.advanceTimeBy(1_000L)
    }
}
