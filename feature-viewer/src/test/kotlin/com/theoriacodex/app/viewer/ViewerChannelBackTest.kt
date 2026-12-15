package com.theoriacodex.app.viewer

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerChannelBackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val owner = testViewerOwner()
    private val dispatcher get() = compose.activity.onBackPressedDispatcher

    @Test fun `starting a Back gesture stops the Channel, and cancelling it leaves the Channel stopped with the controls showing (ADR 0259)`() {
        installHangingLoader()
        owner.replaceSession(session("back", listOf(post("a"), post("b"))))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        compose.runOnIdle { owner.onAction(ViewerAction.SetSlideshow(true)) }

        compose.runOnUiThread { dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT)) }
        compose.runOnIdle { assertEquals("the gesture's start stops it", false, owner.state.value.controls.slideshow) }

        compose.runOnUiThread {
            dispatcher.dispatchOnBackProgressed(BackEventCompat(40f, 0f, 0.3f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackCancelled()
        }
        compose.runOnIdle {
            val state = owner.state.value
            assertEquals(Triple(false, true, "a"), Triple(state.controls.slideshow, owner.chrome.value.visible, state.currentPage?.post?.id?.sourcePostId))
        }
    }
}
