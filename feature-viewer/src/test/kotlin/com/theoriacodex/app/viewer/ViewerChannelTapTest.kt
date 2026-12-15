package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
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
class ViewerChannelTapTest {
    @get:Rule val compose = createComposeRule()
    private val owner = testViewerOwner()

    @Test fun `a tap on a running Channel stops it and leaves the controls showing (ADR 0259)`() {
        installHangingLoader()
        owner.replaceSession(session("tap", listOf(post("a"), post("b"))))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        compose.runOnIdle { owner.onAction(ViewerAction.SetSlideshow(true)) }
        compose.onRoot().performTouchInput { click(center) }
        compose.mainClock.advanceTimeBy(TAP_SETTLE_MS)
        compose.runOnIdle {
            assertEquals(false to true, owner.state.value.controls.slideshow to owner.chrome.value.visible)
            assertEquals(0, owner.state.value.currentPageIndex)
        }
    }

    private companion object {
        const val TAP_SETTLE_MS = 1_000L
    }
}
