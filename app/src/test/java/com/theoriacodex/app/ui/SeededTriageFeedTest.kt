package com.theoriacodex.app.ui

import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.navigation.TriageSeed
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class SeededTriageFeedTest {
    @Test
    fun `a page that adds no posts still counts as loaded, so the deck asks for the next one`() = runTest {
        val owner = FakeFeedOwner(ViewerFeedSnapshot("q", listOf(testPost()), canLoadMore = true, loadGeneration = 1L))
        val feed = owner.seededTriageFeed("q", TriageSeed.Unfiltered, ofCreator = false, lengths = flowOf(emptyMap()))
        val before = feed.snapshots.first()

        owner.viewerFeedChanges.value = owner.viewerFeed.copy(loadGeneration = 2L)
        val after = feed.snapshots.first()

        assertEquals(before.posts, after.posts)
        assertNotEquals(before.loaded, after.loaded)
    }
}

private class FakeFeedOwner(initial: ViewerFeedSnapshot) : ViewerFeedOwner {
    override val viewerFeedChanges = MutableStateFlow(initial)
    override val viewerFeed get() = viewerFeedChanges.value
    override val streamSource = ViewerStreamSource.SEARCH
    override val related: RelatedPostsRouteController get() = error("unused")
    override fun loadNextPage() = Unit
    override fun rememberResolvedPost(post: Post) = Unit
}
