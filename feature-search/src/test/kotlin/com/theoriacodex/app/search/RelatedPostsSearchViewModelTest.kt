package com.theoriacodex.app.search

import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchEffect
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.data.repository.ViewerStreamSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class RelatedPostsSearchViewModelTest : SearchViewModelTestFixture() {
    @Test
    fun `committed like loads related posts without mutating canonical results and unlike clears shelf`() =
        runTest(mainDispatcherRule.dispatcher) {
            val seed = testPost(source = SourceKey.PIXIV, sourcePostId = "seed")
            val related = testPost(source = SourceKey.PIXIV, sourcePostId = "related")
            val adapter = ViewModelSearchAdapter().apply { resultFactory = { listOf(seed) } }
            val loader = FakeRelatedPostsLoader(listOf(related))
            val viewModel = viewModel(adapter, relatedPostsLoader = loader)
            restore(viewModel)
            viewModel.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
            viewModel.onAction(SearchAction.AddIncludeTerm(com.theoriacodex.domain.model.SearchTerm("seed")))
            viewModel.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()

            viewModel.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
            advanceUntilIdle()

            assertEquals(listOf("seed"), resultIds(viewModel))
            assertEquals(
                listOf("related"),
                (viewModel.state.value.relatedPosts as RelatedPostsUiState.Loaded)
                    .posts.map { post -> post.id.sourcePostId },
            )
            assertEquals(listOf(seed.id), loader.requests)

            val effect = async { viewModel.effects.first() }
            viewModel.onAction(SearchAction.OpenRelatedResult(0, listOf(related)))
            val open = effect.await() as SearchEffect.OpenViewer
            assertEquals(ViewerStreamSource.RELATED, open.context.streamSource)
            assertEquals(false, open.liveSearchBinding)

            viewModel.related.onLikeCommitted(seed, LikeToggleOutcome.UNLIKED)
            assertEquals(RelatedPostsUiState.Idle, viewModel.state.value.relatedPosts)
        }

    @Test
    fun `opening a related post closes an open restore so the grid keeps its place on return`() =
        runTest(mainDispatcherRule.dispatcher) {
            val seed = testPost(source = SourceKey.PIXIV, sourcePostId = "seed")
            val related = testPost(source = SourceKey.PIXIV, sourcePostId = "related")
            val adapter = ViewModelSearchAdapter().apply { resultFactory = { listOf(seed) } }
            val viewModel = viewModel(adapter, relatedPostsLoader = FakeRelatedPostsLoader(listOf(related)))
            restore(viewModel)
            viewModel.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
            viewModel.onAction(SearchAction.AddIncludeTerm(com.theoriacodex.domain.model.SearchTerm("seed")))
            viewModel.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()
            viewModel.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
            advanceUntilIdle()
            assertNotNull(viewModel.openScrollState())

            val effect = async { viewModel.effects.first() }
            viewModel.onAction(SearchAction.OpenRelatedResult(0, listOf(related)))
            effect.await() as SearchEffect.OpenViewer

            assertNull(viewModel.openScrollState())
        }

    @Test
    fun `a related post that copies a result never becomes a second card, whether folded already or new here (ADR 0077)`() =
        runTest(mainDispatcherRule.dispatcher) {
            val seed = testPost(source = SourceKey.PIXIV, sourcePostId = "seed")
            val card = testPost(source = SourceKey.PIXIV, sourcePostId = "card").copy(contentHash = FILE)
            val folded = testPost(source = SourceKey.PIXIV, sourcePostId = "folded").copy(contentHash = FILE)
            val other = testPost(source = SourceKey.PIXIV, sourcePostId = "other").copy(contentHash = FILE)
            val adapter = ViewModelSearchAdapter().apply { resultFactory = { listOf(seed, card, folded) } }
            val viewModel = viewModel(adapter, relatedPostsLoader = FakeRelatedPostsLoader(listOf(folded, other)))
            restore(viewModel)
            viewModel.onAction(SearchAction.SelectMode(QueryMode.Source(SourceKey.PIXIV)))
            viewModel.onAction(SearchAction.AddIncludeTerm(com.theoriacodex.domain.model.SearchTerm("seed")))
            viewModel.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()
            viewModel.related.onLikeCommitted(seed, LikeToggleOutcome.LIKED)
            advanceUntilIdle()

            assertEquals(listOf(other), (viewModel.state.value.relatedPosts as RelatedPostsUiState.Loaded).posts)
            viewModel.related.onLikeCommitted(other, LikeToggleOutcome.LIKED)
            advanceUntilIdle()

            assertEquals(listOf("seed", "card"), resultIds(viewModel))
            assertEquals(setOf(folded.id, other.id), viewModel.viewerFeed.copies[card.id])
        }

    private fun SearchViewModel.openScrollState() =
        (state.value.restoration as SearchRestorationUiState.Restored).scrollState

    private companion object {
        const val FILE = "0123456789abcdef0123456789abcdef"
    }
}

private class FakeRelatedPostsLoader(
    private val posts: List<Post>,
) : RelatedPostsLoading {
    val requests = mutableListOf<PostId>()
    override fun supports(source: SourceKey): Boolean = source == SourceKey.PIXIV
    override suspend fun load(seed: Post): List<Post> {
        requests += seed.id
        return posts
    }
}
