package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.forOriginalNavigation
import com.theoriacodex.app.viewer.viewerPostNavigation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
            .queued()
        state = state.act(ViewerAction.SelectPage(1))
        assertEquals(listOf("a", "x", "b", "c", "d"), state.order())
        state = state.queued(entry(2, "x"))
        assertEquals(listOf("a", "b", "x", "c", "d"), state.order())
    }

    @Test fun `queueing again the post a played post followed moves only that post, and the played post stays where it was shown (ADR 0260)`() {
        var state = opened().queued(entry(1, "x"))
        state = state.act(ViewerAction.SelectPage(state.pages.indexOfFirst { it.post.id.sourcePostId == "x" })).queued()
        state = state.act(ViewerAction.SelectPage(1)).queued(entry(2, "a"))
        assertEquals(listOf("x", "b", "a", "c", "d"), state.order())
        state = state.act(ViewerAction.SelectPage(0)).queued()
        assertEquals(listOf("x", "b", "a", "c", "d"), state.order())
    }

    @Test fun `playing again the post a queued run followed keeps the run in that post's place and goes on with the stream (ADR 0260)`() {
        var state = opened().queued(entry(1, "x"), entry(2, "y"))
        state = state.select("x").queued(entry(2, "y")).select("y").queued().queued(entry(3, "a")).select("a").queued()
        assertEquals(listOf("x", "y", "a", "b", "c", "d"), state.order())
        assertEquals(2, viewerPostNavigation(state).currentIndex)
    }

    @Test fun `a queued post outside the stream saves the post it followed as the place to come back to`() {
        var state = opened().queued(entry(1, "x"))
        state = state.act(ViewerAction.SelectPage(state.pages.indexOfFirst { it.post.id.sourcePostId == "x" }))
        assertEquals("a", state.forOriginalNavigation().currentPage?.post?.id?.sourcePostId)
    }

    @Test fun `More like this on a queued post from outside the stream follows that post and hangs from the stream post it followed (ADR 0260)`() {
        var state = opened().queued(entry(1, "x")).select("x").queued().related("x").select("r1")
        assertEquals(listOf("a", "x", "r1", "r2", "b"), state.order())
        val navigation = viewerPostNavigation(state)
        assertEquals("a", navigation.branchAnchor?.sourcePostId)
        assertEquals(0, navigation.stripAnchorIndex)
        state = state.act(ViewerAction.SelectPage(navigation.sourceIndices[navigation.currentIndex - 1]))
        assertEquals("x", state.currentPage?.post?.id?.sourcePostId)
        assertEquals(listOf("a", "x", "r1", "r2", "b"), state.order())
        val fromB = opened(on = 1).queued(entry(1, "x")).select("x").queued().related("x").select("r1")
        assertEquals(listOf("b", "x", "r1", "r2", "c"), fromB.order())
        assertEquals(1, viewerPostNavigation(fromB).stripAnchorIndex)
    }

    @Test fun `a related branch opened on a queued post saves the stream post it followed as the place to come back to (ADR 0260)`() {
        val state = opened(on = 1).queued(entry(1, "x")).select("x").queued().related("x").select("r1")
        assertEquals("b", state.forOriginalNavigation().currentPage?.post?.id?.sourcePostId)
    }

    @Test fun `a queued post played from a related branch follows the post the branch was opened on, and the feed goes on from there in its own order (ADR 0260)`() {
        val state = longer(on = 4).related("s4").select("r1").queued(entry(1, "s1")).select("s1").queued()
        assertEquals(listOf("s0", "s2", "s3", "s4", "s1", "s5"), state.order())
        assertEquals(4, viewerPostNavigation(state).currentIndex)
        val shelfWithFeedPost = longer(on = 2).related("s2", "s5", "r1").select("r1").queued(entry(1, "x")).select("x").queued()
        assertEquals(listOf("s0", "s1", "s2", "x", "s3", "s4", "s5"), shelfWithFeedPost.order())
        val onFeedResultInBranch = longer(on = 2).related("s2", "s5", "r1").select("s5").queued(entry(1, "x")).select("x").queued()
        assertEquals(listOf("s0", "s1", "s2", "x", "s3", "s4", "s5"), onFeedResultInBranch.order())
        assertEquals(3, viewerPostNavigation(onFeedResultInBranch).currentIndex)
        val onPlayedExtraInBranch = opened().queued(entry(1, "x"), entry(2, "y")).select("x").queued(entry(2, "y")).select("y").queued()
            .select("x").related("x", "y", "r1").select("y").queued(entry(3, "z")).select("z").queued()
        assertEquals(listOf("a", "x", "y", "z", "b", "c", "d"), onPlayedExtraInBranch.order())
        assertEquals(3, viewerPostNavigation(onPlayedExtraInBranch).currentIndex)
        val openedOnQueued = longer(on = 4).queued(entry(1, "x")).select("x").queued().related("x").select("r1").queued(entry(2, "y")).select("y").queued()
        assertEquals(listOf("s0", "s1", "s2", "s3", "s4", "x", "y", "s5"), openedOnQueued.order())
        val relatedOfRelated = longer(on = 4).queued(entry(1, "x")).select("x").queued().related("x").select("r1").related("r1", "r3").select("r3")
        assertEquals(listOf("s0", "s1", "s2", "s3", "s4", "x", "y", "s5"), relatedOfRelated.queued(entry(2, "y")).select("y").queued().order())
    }

    @Test fun `More like this on a played stream post goes on with the post shown after it (ADR 0260)`() {
        val state = longer(on = 4).queued(entry(1, "s1")).select("s1").queued().related("s1").select("r1")
        assertEquals(listOf("s1", "r1", "r2", "s5"), state.order())
    }

    @Test fun `a queued post played from a branch whose first related post is the next feed post goes on with that post (ADR 0260)`() {
        val recorded = longer(on = 0).queued(entry(1, "s1")).select("s1").queued().select("s2")
        assertEquals(listOf("s0", "s1", "s2", "s3", "s4", "s5"), recorded.queue.shown.map { it.sourcePostId })
        val state = recorded.related("s2", "s3", "r1").select("r1").queued(entry(2, "x")).select("x").queued()
        assertEquals(listOf("s0", "s1", "s2", "x", "s3", "s4", "s5"), state.order())
        assertEquals(3, viewerPostNavigation(state).currentIndex)
    }

    @Test fun `a related branch that holds the next shown post goes on with the first shown post outside it (ADR 0260)`() {
        val state = opened().queued(entry(1, "c")).select("c").queued().related("c", "r1", "b").select("r1")
        assertEquals(listOf("c", "r1", "b", "d"), state.order())
        assertEquals(listOf("c", "r1", "b", "d"), state.select("b").order())
        val laterFeedPost = opened().queued(entry(1, "c")).select("c").queued().related("c", "d", "r1").select("r1")
        assertEquals(listOf("c", "d", "r1", "b"), laterFeedPost.order())
    }

    @Test fun `a new related branch does not keep the places of an earlier branch's posts (ADR 0260)`() {
        val played = longer(on = 4).related("s4").select("r1").queued(entry(1, "x")).select("x").queued()
        assertEquals(listOf("s2", "r1", "r3", "s3", "x"), played.select("s2").related("s2", "r1", "r3").select("r1").order())
    }

    @Test fun `a queued post that a later page of the stream contains joins the stream there and stays when it leaves the queue (ADR 0282)`() {
        val state = opened().queued(entry(1, "x")).act(ViewerAction.AppendPosts(identity, listOf(post("e"), post("x"), post("f")))).queued()
        assertEquals(listOf("a", "b", "c", "d", "e", "x", "f"), state.order())
        assertEquals(1, state.pages.count { it.post.id.sourcePostId == "x" })
    }

    @Test fun `a queued post that was already played stays where it was shown when the stream later supplies it (ADR 0282)`() {
        val state = opened().queued(entry(1, "x")).select("x").queued().act(ViewerAction.AppendPosts(identity, listOf(post("e"), post("x"), post("f"))))
        assertEquals(listOf("a", "x", "b", "c", "d", "e", "f"), state.order())
        assertEquals(1, state.pages.count { it.post.id.sourcePostId == "x" })
    }

    @Test fun `a waiting queued post the stream supplies is listed once in a related branch's strip (ADR 0282)`() {
        val state = opened().queued(entry(1, "x")).act(ViewerAction.AppendPosts(identity, listOf(post("e"), post("x")))).related("a").select("r1")
        assertEquals(listOf("a", "r1", "x", "r2", "b"), state.order())
        assertEquals(listOf("a", "x", "b", "c", "d", "e"), viewerPostNavigation(state).stripPosts(state, emptyList()).map { it.id.sourcePostId })
    }

    @Test fun `a queued post whose lookup failed is played and skipped in its place, and the Channel goes on with the stream (ADR 0260)`() {
        var state = createViewerUiState(identity, stream.take(2)).act(ViewerAction.SetSlideshow(true)).queued(entry(1, "x"))
        state = state.act(ViewerAction.ResolutionFailed(identity, PostId(SourceKey.PIXIV, "x"), "gone", recoverable = false))
        val media = requireNotNull(state.currentMedia)
        state = state.act(ViewerAction.MediaReady(identity, media.key, media.loadGeneration))
        state = reduceViewerState(state, ViewerAction.AdvanceDue(state.visit), VIEWER_SLIDESHOW_IMAGE_MS).state
        assertEquals("b", state.currentPage?.post?.id?.sourcePostId)
        assertTrue(state.controls.slideshow)
        assertEquals(listOf("a", "x", "b"), state.order())
        assertTrue(state.queue.entries.isEmpty())
    }

    @Test fun `a played queue entry keeps the order linear in a twenty thousand post feed (ADR 0260)`() {
        val feed = List(LONG_FEED) { post("p$it") }
        var state = createViewerUiState(identity, feed).act(ViewerAction.QueueChanged(listOf(ViewerQueueEntry(1, feed.last()))))
        state = state.act(ViewerAction.SelectPage(feed.lastIndex))
        assertEquals(listOf("p0", "p${feed.lastIndex}", "p1"), state.order().take(3))
        val started = System.nanoTime()
        repeat(LONG_FEED_ORDERS) { viewerPostNavigation(state) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("$LONG_FEED_ORDERS orders took $elapsedMs ms", elapsedMs < LONG_FEED_BUDGET_MS)
    }

    private fun opened(on: Int = 0) = createViewerUiState(identity, stream, initialPageIndex = on)

    private fun longer(on: Int) = createViewerUiState(identity, List(6) { post("s$it") }, initialPageIndex = on)

    private fun ViewerUiState.select(post: String) = act(ViewerAction.SelectPage(pages.indexOfFirst { it.post.id.sourcePostId == post }))

    private fun ViewerUiState.related(seed: String, vararg shelf: String = arrayOf("r1", "r2")) = act(
        ViewerAction.IncludeRelatedPosts(identity, pages.first { it.post.id.sourcePostId == seed }.post.id, shelf.map(::post)),
    )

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

    private companion object {
        const val LONG_FEED = 20_000
        const val LONG_FEED_ORDERS = 10
        const val LONG_FEED_BUDGET_MS = 1_000L
    }
}
