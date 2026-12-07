package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.forOriginalNavigation
import com.theoriacodex.app.viewer.viewerPostNavigation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class ViewerQueueOrderTest {
    private val identity = ViewerSessionIdentity(value = "queue", queryHash = "query")
    private val stream = listOf(post("a"), post("b"), post("c"), post("d"))

    @Test fun `a queued post plays right after the current one and is skipped at its old place (ADR 0260)`() {
        val state = opened().queued(entry(1, "d"), entry(2, "x"))
        assertEquals(listOf("a", "d", "x", "b", "c"), state.order())
        assertEquals(listOf("a", "b", "c", "d"), viewerPostNavigation(state).originalPosts.map { it.id.sourcePostId })
    }

    @Test fun `playing a queued post keeps it where it was shown, and the rest of the queue follows it (ADR 0260)`() {
        var state = opened().queued(entry(1, "d"), entry(2, "x"))
        state = state.act(ViewerAction.SelectPage(state.pages.indexOfFirst { it.post.id.sourcePostId == "d" }))
        state = state.act(ViewerAction.QueueConsumed(1, follows = stream[0].id))
        assertEquals(listOf("a", "d", "x", "b", "c"), state.order())
        assertEquals(1, viewerPostNavigation(state).currentIndex)
    }

    @Test fun `a hidden Viewer does not own the queue, so its order stays the stream (ADR 0260)`() {
        val state = opened().act(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = true)).queued(entry(1, "d"))
        assertEquals(listOf("a", "b", "c", "d"), state.order())
    }

    @Test fun `queueing a played post again moves it after the current post`() {
        var state = opened().queued(entry(1, "x"))
        state = state.act(ViewerAction.SelectPage(state.pages.indexOfFirst { it.post.id.sourcePostId == "x" }))
            .act(ViewerAction.QueueConsumed(1, follows = stream[0].id)).queued()
        state = state.act(ViewerAction.SelectPage(1))
        assertEquals(listOf("a", "x", "b", "c", "d"), state.order())
        state = state.queued(entry(2, "x"))
        assertEquals(listOf("a", "b", "x", "c", "d"), state.order())
    }

    @Test fun `a queued post outside the stream saves the post it followed as the place to come back to`() {
        var state = opened().queued(entry(1, "x"))
        state = state.act(ViewerAction.SelectPage(state.pages.indexOfFirst { it.post.id.sourcePostId == "x" }))
            .act(ViewerAction.QueueConsumed(1, follows = stream[0].id))
        assertEquals("a", state.forOriginalNavigation().currentPage?.post?.id?.sourcePostId)
    }

    private fun opened() = createViewerUiState(identity, stream)

    private fun ViewerUiState.queued(vararg entries: ViewerQueueEntry) = act(ViewerAction.QueueChanged(entries.toList()))

    private fun ViewerUiState.order() = viewerPostNavigation(this).pages.map { it.post.id.sourcePostId }

    private fun ViewerUiState.act(action: ViewerAction): ViewerUiState = reduceViewerState(this, action).state

    private fun entry(id: Long, post: String) = ViewerQueueEntry(id, stream.firstOrNull { it.id.sourcePostId == post } ?: post(post))

    private fun post(id: String): Post {
        val ref = ImageRef(url = "https://media.example/$id.jpg", localPath = null, mime = "image/jpeg", progressiveUrls = emptyList())
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = ref, full = ref, media = listOf(ref), pageUrl = null,
            width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
        )
    }
}
