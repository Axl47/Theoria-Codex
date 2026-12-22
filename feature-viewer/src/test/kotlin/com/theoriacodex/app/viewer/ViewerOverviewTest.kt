package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerOverviewTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `a feed page arriving leaves an open overview open`() {
        val gallery = testPost(sourcePostId = "gallery").copy(media = (1..3).map { ImageRef(null, "/missing-$it.jpg", "image/jpeg") })
        val launch = ViewerSession(listOf(gallery), ViewerLaunchContext("q", 0, ViewerStreamSource.SEARCH, 0), sessionId = "overview")
        val state = ViewerTestState(reduceViewerState(ViewerUiState.Empty, launch.toReplaceViewerSessionAction()).state)
        fun reduce(action: ViewerAction) { state.onAction(action) }
        compose.setContent {
            MaterialTheme {
                ViewerScreen(
                    uiState = state.value, chrome = state.chrome, host = ViewerScreenHost(onAction = ::reduce),
                )
            }
        }
        compose.runOnIdle { reduce(ViewerAction.SetOverviewVisible(true)) }
        compose.runOnIdle { assertTrue(state.value.overview.visible) }
        compose.runOnIdle { reduce(ViewerAction.AppendPosts(requireNotNull(state.value.session), listOf(testPost(sourcePostId = "next")))) }
        compose.runOnIdle { assertTrue(state.value.overview.visible) }
    }

    @Test fun `the top bar's Back closes an open overview, not the Viewer`() {
        val gallery = testPost(sourcePostId = "gallery").copy(media = (1..3).map { ImageRef(null, "/missing-$it.jpg", "image/jpeg") })
        val launch = ViewerSession(listOf(gallery), ViewerLaunchContext("q", 0, ViewerStreamSource.SEARCH, 0), sessionId = "overview-back")
        val state = ViewerTestState(reduceViewerState(ViewerUiState.Empty, launch.toReplaceViewerSessionAction()).state)
        val actions = mutableListOf<ViewerAction>()
        fun reduce(action: ViewerAction) { actions += action; state.onAction(action) }
        compose.setContent { MaterialTheme { ViewerScreen(uiState = state.value, chrome = state.chrome, host = ViewerScreenHost(onAction = ::reduce)) } }
        compose.runOnIdle { reduce(ViewerAction.SetOverviewVisible(true)) }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.runOnIdle {
            assertFalse(state.value.overview.visible)
            assertFalse(actions.any { it is ViewerAction.PrepareDismiss })
        }
    }

    @Test fun `choosing a page in the overview shows it and closes the overview`() {
        val gallery = testPost(sourcePostId = "gallery").copy(media = (1..3).map { ImageRef(null, "/missing-$it.jpg", "image/jpeg") })
        val state = ViewerTestState(createViewerUiState(ViewerSessionIdentity("overview-choice"), listOf(gallery)))
        compose.setContent { MaterialTheme { ViewerScreen(uiState = state.value, chrome = state.chrome, host = ViewerScreenHost(onAction = state::onAction)) } }
        compose.runOnIdle { state.onAction(ViewerAction.SetOverviewVisible(true)) }
        compose.onNodeWithText("2").performClick()
        compose.runOnIdle {
            assertEquals(1, state.value.currentPage?.selectedMediaIndex)
            assertFalse(state.value.overview.visible)
        }
    }

    @Test fun `a series' one-page chapter offers the overview to the dock and the reducer alike, a loading one does not (ADR 0254)`() {
        val reading = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT)
        val chapter = testPost(sourcePostId = "chapter").copy(media = listOf(ImageRef(null, "/missing-1.jpg", "image/jpeg")))
        val session = ViewerSessionIdentity("one-page")
        val settled = createViewerUiState(session, listOf(chapter), series = reading)
        assertTrue(viewerOverviewAvailable(settled.currentPage, reading))
        assertTrue(settled.overview.available)
        assertTrue(reduceViewerState(settled, ViewerAction.SetOverviewVisible(true)).state.overview.visible)

        val feed = createViewerUiState(session, listOf(chapter))
        assertFalse(viewerOverviewAvailable(feed.currentPage, null))
        assertFalse(reduceViewerState(feed, ViewerAction.SetOverviewVisible(true)).state.overview.visible)

        val loading = createViewerUiState(
            session, listOf(chapter.copy(media = emptyList(), full = null, galleryLengthUnknown = true)),
            requiresResolution = { true }, series = reading,
        )
        assertFalse(viewerOverviewAvailable(loading.currentPage, reading))
        assertFalse(reduceViewerState(loading, ViewerAction.SetOverviewVisible(true)).state.overview.visible)
    }
}
