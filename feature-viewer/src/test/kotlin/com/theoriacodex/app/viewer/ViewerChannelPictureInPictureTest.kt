package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerBlocker
import com.theoriacodex.app.viewer.state.channelDeadline
import com.theoriacodex.app.viewer.state.queueOwner
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerChannelPictureInPictureTest {
    @get:Rule val compose = createComposeRule()
    private val owner = testViewerOwner()
    private val pip = mutableStateOf(false)
    private val host = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        override val lifecycle: Lifecycle get() = registry
    }

    @Test fun `picture-in-picture keeps a Channel running and the queue owned, whichever arrives first, and closing the window hides it at once (ADR 0259)`() {
        owner.replaceSession(session("pip", listOf(post("a"), post("b"))))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            CompositionLocalProvider(LocalLifecycleOwner provides host) {
                ViewerChannelEffects(uiState, remember { ViewerScreenState() }, pip.value, owner::onAction)
            }
        }
        compose.runOnIdle { owner.onAction(ViewerAction.SetSlideshow(true)) }
        assertShown("on screen")

        enterPictureInPicture(pauseFirst = true)
        assertShown("paused, then picture-in-picture")
        leavePictureInPicture()
        enterPictureInPicture(pauseFirst = false)
        assertShown("picture-in-picture, then paused")

        compose.runOnIdle {
            host.registry.currentState = Lifecycle.State.CREATED
            assertTrue("a stopped window hides the Viewer before Compose runs again", ViewerBlocker.HIDDEN in owner.state.value.blockers)
            assertFalse(owner.state.value.queueOwner)
        }
    }

    private fun enterPictureInPicture(pauseFirst: Boolean) {
        compose.runOnIdle { if (pauseFirst) host.registry.currentState = Lifecycle.State.STARTED else pip.value = true }
        compose.runOnIdle { if (pauseFirst) pip.value = true else host.registry.currentState = Lifecycle.State.STARTED }
    }

    private fun leavePictureInPicture() {
        compose.runOnIdle { pip.value = false; host.registry.currentState = Lifecycle.State.RESUMED }
        assertShown("back on screen")
    }

    private fun assertShown(moment: String) {
        compose.waitForIdle()
        compose.runOnIdle {
            val state = owner.state.value
            assertFalse("$moment: hidden", ViewerBlocker.HIDDEN in state.blockers)
            assertTrue("$moment: the queue lost its owner", state.queueOwner)
            assertTrue(state.controls.slideshow)
            assertNotNull("$moment: the Channel has no deadline", state.channelDeadline())
        }
    }
}
