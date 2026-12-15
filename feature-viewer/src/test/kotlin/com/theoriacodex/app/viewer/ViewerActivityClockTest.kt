package com.theoriacodex.app.viewer

import android.app.Application
import android.app.PictureInPictureParams
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.viewer.ViewerOwnerTestData.gif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerActivityClockTest {
    @get:Rule val compose = createComposeRule()
    private val host by lazy { Robolectric.buildActivity(ClockHostActivity::class.java).setup().get() }

    @Test fun `touching the picture restarts the wait before the controls hide (ADR 0211)`() {
        val viewer = showViewer()
        compose.mainClock.advanceTimeBy(4_000)
        nudgePicture()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("the controls outlast the first five seconds", 1, backButtons())
        compose.runOnIdle { assertNull("the touch opens nothing", viewer.value.controls.panel) }

        compose.mainClock.advanceTimeBy(3_500)
        assertEquals("and leave five seconds after the touch", 0, backButtons())
    }

    @Test fun `the playback menu closes 5 s after the last activity anywhere (ADR 0211)`() {
        val viewer = showViewer(ViewerAction.ShowPanel(ViewerPanel.PLAYBACK_SETTINGS))
        compose.mainClock.advanceTimeBy(4_000)
        nudgePicture()
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle { assertEquals(ViewerPanel.PLAYBACK_SETTINGS, viewer.value.controls.panel) }

        compose.mainClock.advanceTimeBy(3_500)
        compose.runOnIdle { assertNull(viewer.value.controls.panel) }
    }

    @Test fun `a key or wheel event sent to the host activity counts as activity (ADR 0211)`() {
        listOf<(ClockHostActivity) -> Unit>(
            { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)) },
            { it.dispatchGenericMotionEvent(wheelTurn()) },
        ).forEach { input ->
            val before = host.viewerActivityClock.ticks
            input(host)
            assertTrue(host.viewerActivityClock.ticks > before)
        }

        showViewer()
        compose.mainClock.advanceTimeBy(4_000)
        compose.runOnIdle { host.dispatchGenericMotionEvent(wheelTurn()) }
        settleFrame()
        compose.mainClock.advanceTimeBy(2_000)
        assertEquals("the Viewer runs on its host's clock", 1, backButtons())
    }

    @Test fun `a touch inside the info dialog counts as activity (ADR 0211)`() = assertInfoCountsTouches()

    @Config(qualifiers = "w1000dp-h700dp")
    @Test fun `a touch inside the info side panel counts as activity (ADR 0211)`() = assertInfoCountsTouches()

    private fun assertInfoCountsTouches() {
        showViewer(ViewerAction.ShowPanel(ViewerPanel.INFO))
        compose.mainClock.advanceTimeBy(1_000)
        val before = host.viewerActivityClock.ticks
        compose.onNodeWithText("Share").performTouchInput { down(center); cancel() }
        assertTrue(host.viewerActivityClock.ticks > before)
    }

    private fun showViewer(vararg actions: ViewerAction): ViewerTestState {
        val posts = listOf(post("a", media = listOf(gif("a.gif"))), post("b"))
        val opened = reduceViewerState(ViewerUiState.Empty, session("clock", posts).toReplaceViewerSessionAction()).state
        val viewer = ViewerTestState(opened)
        actions.forEach(viewer::onAction)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalContext provides host) {
                MaterialTheme { ViewerScreen(viewer.value, viewer.chrome, ViewerScreenHost(onAction = viewer::onAction)) }
            }
        }
        return viewer
    }

    private fun nudgePicture() {
        compose.onAllNodes(isRoot())[0].performTouchInput {
            down(Offset(width * 0.5f, height * 0.5f))
            moveTo(Offset(width * 0.5f, height * 0.42f))
            moveTo(Offset(width * 0.5f, height * 0.42f))
            advanceEventTime(200)
            up()
        }
        settleFrame()
    }

    private fun settleFrame() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun wheelTurn(): MotionEvent =
        MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_SCROLL, 10f, 10f, 0).apply { source = InputDevice.SOURCE_MOUSE }

    private fun backButtons() = compose.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().size

    class ClockHostActivity : ViewerHostActivity() {
        override val viewerPictureInPictureActive = false
        override val viewerAutoPictureInPicture by lazy { ViewerAutoPictureInPicture(this) }
        override val viewerRotation = ViewerRotationState()
        override val keepViewerPlayingOnPause = false
        override fun requestViewerPictureInPicture(params: PictureInPictureParams) = false
    }
}
