package com.theoriacodex.app.viewer

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.closingPresentation
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerClosingBackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val state = mutableStateOf(createViewerUiState(ViewerSessionIdentity("closing"), listOf(testPost())))
    private val viewerShown = mutableStateOf(true)
    private val actions = mutableListOf<ViewerAction>()
    private var backsBehind = 0

    private val destination = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    private val host = ViewerScreenHost(onAction = { action ->
        actions += action
        state.value = reduceViewerState(state.value, action).state
    })

    @Before fun showViewer() {
        compose.setContent {
            BackHandler { backsBehind++ }
            if (viewerShown.value) {
                CompositionLocalProvider(LocalLifecycleOwner provides destination) {
                    MaterialTheme { ViewerScreen(uiState = state.value, host = host) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun routeLeavesWithoutReturn() {
        compose.runOnUiThread {
            state.value = state.value.closingPresentation()
            destination.lifecycle.currentState = Lifecycle.State.CREATED
        }
        compose.waitForIdle()
    }

    private fun viewerGone() {
        viewerShown.value = false
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun `two Backs on a Viewer with no card to return to - the second runs on the screen behind (ADR 0208)`() {
        pressBack()
        assertTrue(ViewerAction.Dismiss in actions)
        pressBack()
        routeLeavesWithoutReturn()
        assertEquals("a Back must not act while the Viewer is still shown", 0, backsBehind)

        viewerGone()
        assertEquals(1, backsBehind)
        assertEquals(1, actions.count { it == ViewerAction.PrepareDismiss })
    }

    @Test fun `a Viewer told to leave without closing first holds Back until it is gone (ADR 0208)`() {
        routeLeavesWithoutReturn()
        pressBack()
        assertEquals("a Back must not act while the Viewer is still shown", 0, backsBehind)

        viewerGone()
        assertEquals(1, backsBehind)
    }

    private fun pressBackWithoutAFrame() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.scheduler.runCurrent()
    }

    @Test fun `a second Back before the screen has drawn the closing Viewer is held, not dropped (ADR 0288)`() {
        compose.mainClock.autoAdvance = false
        pressBackWithoutAFrame()
        assertEquals(1, actions.count { it == ViewerAction.PrepareDismiss })
        pressBackWithoutAFrame()
        assertTrue("the second Back must come before the screen reacts", ViewerAction.Dismiss !in actions)

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        routeLeavesWithoutReturn()
        viewerGone()
        assertEquals(1, backsBehind)
        assertEquals(1, actions.count { it == ViewerAction.PrepareDismiss })
    }
}
