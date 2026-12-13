package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerQueueJourneyTest : AppJourneyFixture() {
    @Test
    fun queuedThumbnailsMatchSwipeOrderAndSelection() {
        openRecentSearch(RECENT_SEARCH)
        val outside = posts.getValue(SourceKey.GELBOORU).last()
        container.features.viewerQueue.add(outside)
        queue(NEXT, "Play next")
        activate(card(0))

        fun thumbnail(index: Int) = compose.onNodeWithContentDescription("Open post journey-$index")
        fun selected(index: Int) = compose.onNode(hasContentDescription("Open post journey-$index") and isSelected()).isDisplayed()
        fun left(index: Int) = thumbnail(index).fetchSemanticsNode().boundsInRoot.left
        waitFor("the first post is selected") { selected(0) }
        val last = posts.getValue(SourceKey.GELBOORU).lastIndex
        check(thumbnail(last).isDisplayed()) { "An out-of-feed queued post is missing from the thumbnail strip" }
        check(left(0) < left(NEXT) && left(NEXT) < left(last) && left(last) < left(1))
        val media = compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true)
        compose.waitForIdle()
        media.performTouchInput {
            swipe(start = Offset(width * 0.85f, height * 0.5f), end = Offset(width * 0.15f, height * 0.5f), durationMillis = 400L)
        }
        waitFor("swiping displays the queued post") { watched().lastOrNull() == ids(NEXT).single() }
        if (!thumbnail(NEXT).isDisplayed()) activate(media)
        waitFor("swiping selects the next queued thumbnail") { selected(NEXT) }
        activate(thumbnail(last))
        waitFor("tapping the out-of-feed thumbnail selects its post") { selected(last) && watched().lastOrNull() == outside.id }
        check(left(NEXT) < left(last) && left(last) < left(1))
    }

    @Test
    fun queuedPostsPlayInOrderRightAfterTheOpenedPostAndLeaveTheQueue_adr_0260() {
        openRecentSearch(RECENT_SEARCH)
        queue(LATER, "Add to queue")
        queue(NEXT, "Play next")
        longPress(card(NEXT))
        activate(compose.onNodeWithContentDescription("Remove from queue"))
        queue(NEXT, "Play next")

        activate(card(0))
        activate(compose.onNodeWithContentDescription("Start slideshow"))

        waitFor("the Channel plays the queue, then the stream", timeoutMillis = PLAY_MS, clockStepMillis = CHANNEL_CLOCK_STEP_MS, diagnostics = {
            "watched ${watched().map { it.sourcePostId }}, queue ${container.features.viewerQueue.entries.value.map { it.post.id.sourcePostId }}"
        }) { watched().take(4) == ids(0, NEXT, LATER, 1) }
        assertTrue(container.features.viewerQueue.entries.value.isEmpty())
    }

    private fun queue(index: Int, action: String) {
        longPress(card(index))
        activate(compose.onNodeWithText(action))
        waitFor("the post is queued") { container.features.viewerQueue.entries.value.any { it.post.id == ids(index).single() } }
    }

    private fun card(index: Int) = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV)[index].id)).also { node ->
        waitFor("result $index is displayed") { node.isDisplayed() }
    }

    private fun ids(vararg indices: Int): List<PostId> = indices.map { posts.getValue(SourceKey.PIXIV)[it].id }

    private fun watched(): List<PostId> =
        io { container.data.recentsRepository.observeWatchedPosts().first() }.sortedBy { it.viewedAtEpochMs }.map { it.post.id }.distinct()

    private companion object {
        const val NEXT = 5
        const val LATER = 3
        const val RECENT_SEARCH = "journey:queue"
        const val PLAY_MS = 120_000L
    }
}
