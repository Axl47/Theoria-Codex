package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.related.LocalRelatedPostsSupport
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.components.PostMenuActions
import com.theoriacodex.app.ui.components.PostQueueActions
import com.theoriacodex.app.ui.navigation.LocalTrailOpener
import com.theoriacodex.app.ui.navigation.TrailOpener
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerBlocker
import com.theoriacodex.app.viewer.state.ViewerPanel
import com.theoriacodex.app.viewer.state.channelDeadline
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.Post
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerUpNextTest {
    @get:Rule val compose = createComposeRule()

    private val queue = ViewerQueue()
    private val owner = testViewerOwner(queue = queue)
    private val feed = listOf("a", "b", "c", "d").map { post(it).copy(canonicalTags = listOf("mountain")) }

    @Test fun `the chip counts the waiting posts as they play and opens the sheet, which holds the Channel (ADR 0259, 0260)`() {
        queue.add(feed[2])
        queue.add(feed[3])
        show()
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).assertTextEquals("Up next · 2")
        compose.onNodeWithContentDescription("Up next, 2 queued").assertExists()
        assertTrue(left("viewer-trail-chip-similar") < left(VIEWER_UP_NEXT_TAG) && left(VIEWER_UP_NEXT_TAG) < left("viewer-trail-add"))

        compose.runOnIdle { owner.onAction(ViewerAction.SelectPage(2)) }
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).assertTextEquals("Up next · 1")

        compose.runOnIdle {
            owner.onAction(ViewerAction.SetSlideshow(true))
            owner.onAction(ViewerAction.SetChromeVisible(true))
            assertNotNull(owner.state.value.channelDeadline())
        }
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).performClick()
        compose.runOnIdle {
            assertEquals(ViewerPanel.UP_NEXT, owner.state.value.controls.panel)
            assertNull(owner.state.value.channelDeadline())
        }
    }

    @Test fun `emptying the queue from the sheet leaves its Undo working, and the chip comes back (ADR 0260)`() {
        queue.add(feed[2])
        show()
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).performClick()
        compose.onNodeWithContentDescription("Remove 1 of 1").performClick()
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).assertDoesNotExist()
        compose.onNodeWithText("Nothing queued").assertExists()

        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithContentDescription("Remove 1 of 1").assertExists()
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).assertTextEquals("Up next · 1")
        compose.onNodeWithContentDescription("Close Up next").performClick()
        compose.runOnIdle { assertNull(owner.state.value.controls.panel) }
    }

    @Test fun `when the last queued post plays, the chips after it close the gap gradually (ADR 0260)`() {
        queue.add(feed[2])
        show()
        val before = left("viewer-trail-add")
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { owner.onAction(ViewerAction.SelectPage(2)) }
        val steps = buildList {
            repeat(60) {
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                add(left("viewer-trail-add"))
            }
        }
        val largest = (listOf(before) + steps).zipWithNext { from, to -> from - to }.max()
        assertTrue("moved $largest of ${before - steps.last()} px in one frame: $steps", largest < (before - steps.last()) / 2)
        assertTrue(steps.last() < before)
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).assertDoesNotExist()
    }

    @Test fun `the chip stays while the Viewer is paused or covered, so it does not come and go with the screen (ADR 0260)`() {
        queue.add(feed[2])
        show()
        compose.runOnIdle { owner.onAction(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = true)) }
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).assertTextEquals("Up next · 1")
    }

    @Test fun `a chapter being read shows no chip, because a series does not own the queue (ADR 0260)`() {
        queue.add(feed[2])
        show(ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT))
        compose.onNodeWithTag("viewer-trail-add").assertExists()
        compose.onNodeWithTag(VIEWER_UP_NEXT_TAG).assertDoesNotExist()
    }

    private fun left(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x

    private fun show(series: ViewerSeries? = null) {
        installHangingLoader()
        owner.replaceSession(session("up-next", feed).copy(series = series))
        val posts = mutableStateOf(emptyList<Post>())
        val menu = PostMenuActions(queue = PostQueueActions(posts, queue::playNext, queue::add, queue::remove))
        compose.setContent {
            LaunchedEffect(Unit) { queue.entries.collect { entries -> posts.value = entries.map { it.post } } }
            LaunchedEffect(Unit) { owner.followQueue() }
            val uiState by owner.state.collectAsState()
            CompositionLocalProvider(
                LocalPostMenuActions provides menu,
                LocalTrailOpener provides TrailOpener { TrailOutcome.Opened },
                LocalRelatedPostsSupport provides { true },
            ) {
                MaterialTheme { ViewerScreen(uiState, owner.chrome.collectAsState(), ViewerScreenHost(onAction = owner::onAction)) }
            }
        }
        compose.waitForIdle()
    }
}
