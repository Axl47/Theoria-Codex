package com.theoriacodex.app.journeys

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
    fun queuedPostsPlayInOrderRightAfterTheOpenedPostAndLeaveTheQueue_adr_0260() {
        openRecentSearch(RECENT_SEARCH)
        queue(LATER, "Add to queue")
        queue(NEXT, "Play next")
        longPress(card(NEXT))
        activate(compose.onNodeWithText("Remove from queue"))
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
