package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.viewer.ViewerOwnerTestData.image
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

    @Test fun `a tap on a page edge that stops a Channel turns neither the page nor the post (ADR 0259)`() {
        installHangingLoader()
        val pages = listOf(image("a-0.jpg"), image("a-1.jpg"))
        owner.replaceSession(session("edge", listOf(post("before"), post("a", media = pages), post("after")), startIndex = 1))
        compose.setContent {
            val uiState by owner.state.collectAsState()
            MaterialTheme { ViewerScreen(uiState = uiState, chrome = owner.chrome.collectAsState(), host = ViewerScreenHost(onAction = owner::onAction)) }
        }
        listOf(0 to 0.1f, 0 to 0.9f, 1 to 0.1f, 1 to 0.9f).forEach { (page, edge) ->
            compose.runOnIdle {
                owner.onAction(ViewerAction.SelectMedia(page))
                owner.onAction(ViewerAction.SetSlideshow(true))
            }
            compose.onRoot().performTouchInput { click(percentOffset(edge, 0.5f)) }
            compose.mainClock.advanceTimeBy(TAP_SETTLE_MS)
            compose.runOnIdle {
                val state = owner.state.value
                assertEquals("page $page, edge $edge", false to true, state.controls.slideshow to owner.chrome.value.visible)
                assertEquals("page $page, edge $edge", 1 to page, state.currentPageIndex to state.currentPage?.selectedMediaIndex)
            }
        }
    }

    private companion object {
        const val TAP_SETTLE_MS = 1_000L
    }
}
