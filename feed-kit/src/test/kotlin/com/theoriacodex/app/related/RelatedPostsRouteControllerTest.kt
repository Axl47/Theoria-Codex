package com.theoriacodex.app.related

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RelatedPostsRouteControllerTest {
    @Test
    fun `overall deadline replaces loading with retryable failure`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        var state: RelatedPostsUiState = RelatedPostsUiState.Idle
        val controller = controller(
            seed = seed,
            state = { state },
            updateState = { state = it },
            loader = SuspendingRelatedLoader,
            timeoutMs = 100L,
        )

        controller.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        runCurrent()
        assertTrue(state is RelatedPostsUiState.Loading)

        advanceTimeBy(100L)
        runCurrent()

        assertEquals("Related posts timed out. Try again.", (state as RelatedPostsUiState.Failed).message)
    }

    @Test
    fun `owner cancellation clears without becoming timeout failure`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        var state: RelatedPostsUiState = RelatedPostsUiState.Idle
        val controller = controller(
            seed = seed,
            state = { state },
            updateState = { state = it },
            loader = SuspendingRelatedLoader,
            timeoutMs = 100L,
        )

        controller.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        runCurrent()
        controller.clear()
        advanceTimeBy(100L)
        runCurrent()

        assertEquals(RelatedPostsUiState.Idle, state)
    }

    @Test
    fun `a dependency's cancellation fails the shelf instead of leaving it loading (ADR 0002)`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        var state: RelatedPostsUiState = RelatedPostsUiState.Idle
        val controller = controller(
            seed = seed,
            state = { state },
            updateState = { state = it },
            loader = CancelledDependencyRelatedLoader,
            timeoutMs = 100L,
        )

        controller.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        runCurrent()

        assertEquals("upstream call cancelled", (state as RelatedPostsUiState.Failed).message)
    }

    @Test
    fun `liking a shelf post promotes it and opens a retained next page (ADR 0077)`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val promoted = testPost(sourcePostId = "promoted")
        val sibling = testPost(sourcePostId = "sibling")
        val next = testPost(sourcePostId = "next")
        var state: RelatedPostsUiState = RelatedPostsUiState.Idle
        var canonicalPosts = listOf(seed, testPost(sourcePostId = "tail"))
        val loader = SequencedRelatedLoader(
            mapOf(seed.id to listOf(promoted, sibling), promoted.id to listOf(next)),
        )
        val controller = RelatedPostsRouteController(
            scope = this,
            loader = loader,
            currentState = { state },
            canonicalPosts = { canonicalPosts },
            promotePost = { post, insertionIndex ->
                canonicalPosts = FeedCards(canonicalPosts).inserting(post, insertionIndex).posts
            },
            updateState = { state = it },
        )

        controller.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        runCurrent()
        controller.onLikeCommitted(promoted, LikeToggleOutcome.LIKED)
        runCurrent()

        assertEquals(listOf("seed", "promoted", "tail"), canonicalPosts.map { it.id.sourcePostId })
        assertEquals(listOf(seed.id, promoted.id), loader.requests)
        assertEquals(listOf("next"), state.loadedPosts.map { it.id.sourcePostId })
        assertEquals(1, state.currentPageIndex)

        controller.showPreviousPage()
        assertEquals(listOf("sibling"), state.loadedPosts.map { it.id.sourcePostId })
        controller.showNextPage()
        assertEquals(listOf("next"), state.loadedPosts.map { it.id.sourcePostId })
    }

    @Test
    fun `liking a shelf post that copies a card adds no second card and keeps the shelf in place (ADR 0077)`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val card = testPost(sourcePostId = "card").copy(contentHash = "0123456789abcdef0123456789abcdef")
        val copy = testPost(sourcePostId = "copy").copy(contentHash = card.contentHash)
        var state: RelatedPostsUiState = RelatedPostsUiState.Idle
        var cards = FeedCards(listOf(seed, testPost(sourcePostId = "tail"), card))
        val controller = RelatedPostsRouteController(
            scope = this,
            loader = SequencedRelatedLoader(mapOf(seed.id to listOf(copy), copy.id to listOf(card, testPost(sourcePostId = "next")))),
            currentState = { state },
            canonicalPosts = { cards.posts },
            promotePost = { post, index -> cards = cards.inserting(post, index) },
            updateState = { state = it },
            copies = { cards.copies },
        )

        controller.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
        runCurrent()
        controller.onLikeCommitted(copy, LikeToggleOutcome.LIKED)
        runCurrent()

        assertEquals(listOf("seed", "tail", "card"), cards.posts.map { it.id.sourcePostId })
        assertEquals(listOf("next"), state.loadedPosts.map { it.id.sourcePostId })
        assertEquals(0, state.requestOrNull?.anchorIndexIn(cards.posts.map { it.id }))
        assertEquals(setOf(seed.id, card.id, copy.id), state.retainedLikedPostIds)

        controller.show(copy)
        assertEquals(2, state.requestOrNull?.anchorIndexIn(cards.posts.map { it.id }))
        assertEquals(setOf(card.id, copy.id), state.retainedLikedPostIds)
    }

    @Test
    fun `fullscreen likes from retained pages advance the shelf after loaded or empty outcomes`() = runTest {
        val seed = testPost(sourcePostId = "seed")
        val promoted = testPost(sourcePostId = "promoted")
        val sibling = testPost(sourcePostId = "sibling")
        val next = testPost(sourcePostId = "next")
        val last = testPost(sourcePostId = "last")
        for (nextPosts in listOf(emptyList(), listOf(next))) {
            var state: RelatedPostsUiState = RelatedPostsUiState.Idle
            var canonicalPosts = listOf(seed)
            val loader = SequencedRelatedLoader(mapOf(
                seed.id to listOf(promoted, sibling), promoted.id to nextPosts, sibling.id to listOf(last),
            ))
            val controller = RelatedPostsRouteController(
                scope = this,
                loader = loader,
                currentState = { state },
                canonicalPosts = { canonicalPosts },
                promotePost = { post, index -> canonicalPosts = FeedCards(canonicalPosts).inserting(post, index).posts },
                updateState = { state = it },
            )
            controller.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
            runCurrent()
            controller.onLikeCommitted(promoted, LikeToggleOutcome.LIKED)
            runCurrent()
            controller.onLikeCommitted(sibling, LikeToggleOutcome.LIKED)
            runCurrent()
            assertEquals(listOf(seed.id, promoted.id, sibling.id), loader.requests)
            assertEquals(listOf(seed, promoted, sibling), canonicalPosts)
            assertEquals(listOf(last), state.loadedPosts)
            assertEquals(setOf(seed.id, promoted.id, sibling.id), state.retainedLikedPostIds)
            controller.retry()
            runCurrent()
            assertEquals(setOf(seed.id, promoted.id, sibling.id), state.retainedLikedPostIds)
            controller.clear()
            assertTrue(state.retainedLikedPostIds.isEmpty())
            assertTrue(state.availablePages.flatMap { it.posts }.none { it.id == sibling.id || it.id == promoted.id })
        }
    }

    private fun kotlinx.coroutines.test.TestScope.controller(
        seed: Post,
        state: () -> RelatedPostsUiState,
        updateState: (RelatedPostsUiState) -> Unit,
        loader: RelatedPostsLoading,
        timeoutMs: Long,
    ): RelatedPostsRouteController = RelatedPostsRouteController(
        scope = this,
        loader = loader,
        currentState = state,
        canonicalPosts = { listOf(seed) },
        updateState = updateState,
        requestTimeoutMs = timeoutMs,
    )
}

private object SuspendingRelatedLoader : RelatedPostsLoading {
    override fun supports(source: SourceKey): Boolean = true
    override suspend fun load(seed: Post): List<Post> = awaitCancellation()
}

private object CancelledDependencyRelatedLoader : RelatedPostsLoading {
    override fun supports(source: SourceKey): Boolean = true
    override suspend fun load(seed: Post): List<Post> = throw CancellationException("upstream call cancelled")
}

private class SequencedRelatedLoader(
    private val results: Map<PostId, List<Post>>,
) : RelatedPostsLoading {
    val requests = mutableListOf<PostId>()
    override fun supports(source: SourceKey): Boolean = true
    override suspend fun load(seed: Post): List<Post> {
        requests += seed.id
        return results[seed.id].orEmpty()
    }
}
