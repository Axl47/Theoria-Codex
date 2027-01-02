package com.theoriacodex.app.search.state

import com.theoriacodex.app.search.searchContinuation
import com.theoriacodex.app.search.SearchExecutionResult
import com.theoriacodex.app.search.SearchPageResult
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.QueryHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchPlaceReducerTest {
    @Test
    fun `cancelling a search before it shows anything lets the results on screen page on`() {
        val shown = root(1L, query("shown"))
        val state = showing(shown.query, listOf(post("one")))

        val cancelled = state.reduce(SearchStateChange.BeginRequest(root(2L, query("other"))))
            .reduce(SearchStateChange.RequestCancelled(2L))

        assertEquals(state.content.continuation, cancelled.content.continuation)
        assertFalse(cancelled.hasPendingChanges)
    }

    @Test
    fun `a refresh answered by failure keeps the place of the posts it leaves on screen (ADR 0082)`() {
        val shown = root(1L, query("shown"))
        val state = showing(shown.query, listOf(post("one")))
        val failure = SearchExecutionResult.Failure(
            shown.executionKey, shown.query, shown.sourceScope, emptyList(), "offline",
            searchContinuation(more = false, shown.query, shown.sourceScope),
        )

        val failed = state.reduce(SearchStateChange.BeginRequest(SearchRequest(2L, SearchRequestKind.RETRY, shown.query)))
            .reduce(SearchStateChange.RootResult(2L, failure))

        assertEquals(state.content.cards, failed.content.cards)
        assertEquals(state.content.continuation, failed.content.continuation)
    }

    @Test
    fun `a search cancelled with no answer on screen stays pending, whatever the draft becomes (ADR 0139)`() {
        val placeholder = SearchUiState()
        val failed = placeholder.reduce(SearchStateChange.BeginRequest(root(1L, query("failing"))))
            .reduce(SearchStateChange.RequestFailed(1L, "offline"))
            .let { it.copy(query = it.query.copy(draft = it.query.applied)) }

        for (unanswered in listOf(placeholder, failed)) {
            assertFalse(unanswered.hasPendingChanges)
            val cancelled = unanswered.reduce(SearchStateChange.BeginRequest(root(2L, query("other"))))
                .reduce(SearchStateChange.RequestCancelled(2L))
            assertTrue(cancelled.hasPendingChanges)
            assertFalse(cancelled.draftEdited)
        }
    }

    @Test
    fun `early results left by a cancelled search stay pending until a search completes`() {
        val early = root(1L, query("early"))
        val cancelled = showing(query("shown"), listOf(post("one"))).let {
            it.copy(query = it.query.copy(draft = early.query))
        }.reduce(SearchStateChange.BeginRequest(early))
            .reduce(SearchStateChange.PartialResult(1L, success(early, listOf(post("first")))))
            .reduce(SearchStateChange.RequestCancelled(1L))

        assertNull(cancelled.content.continuation)
        assertTrue(cancelled.hasPendingChanges)
        val replacedAndCancelled = cancelled.reduce(SearchStateChange.BeginRequest(root(2L, query("other"))))
            .reduce(SearchStateChange.RequestCancelled(2L))
        assertTrue(replacedAndCancelled.hasPendingChanges)
        val rerun = root(3L, early.query)
        val completed = replacedAndCancelled.reduce(SearchStateChange.BeginRequest(rerun))
            .reduce(SearchStateChange.RootResult(3L, success(rerun, listOf(post("first"), post("second")))))
        assertFalse(completed.hasPendingChanges)
    }


    @Test
    fun `a page shows early answers below the grid and keeps its place until every source answered`() {
        val shown = root(1L, query("shown"))
        val first = showing(shown.query, listOf(post("one")))
        val loading = first.reduce(SearchStateChange.BeginRequest(page(2L, first)))

        val early = loading.reduce(SearchStateChange.PagePartial(2L, listOf(post("two"))))
        val stale = loading.reduce(SearchStateChange.PagePartial(1L, listOf(post("two"))))
        val cancelled = early.reduce(SearchStateChange.RequestCancelled(2L))
        val finished = early.reduce(SearchStateChange.PageResult(2L, nextPage(shown, listOf(post("two"), post("late")))))

        assertEquals(listOf("one", "two"), early.content.results.map { it.id.sourcePostId })
        assertEquals(2L, early.execution.activeRequestId)
        assertEquals(first.content.continuation, early.content.continuation)
        assertEquals(loading, stale)
        assertEquals(first.content.continuation, cancelled.content.continuation)
        assertTrue(cancelled.content.canLoadMore)
        assertEquals(listOf("one", "two", "late"), finished.content.results.map { it.id.sourcePostId })
        assertNull(finished.execution.activeRequestId)
    }


    private fun SearchUiState.reduce(change: SearchStateChange): SearchUiState = SearchStateReducer.reduce(this, change).state

    private fun root(id: Long, query: Query) = SearchRequest(id, SearchRequestKind.REPLACE, query)

    private fun page(id: Long, state: SearchUiState) = SearchRequest(
        id, SearchRequestKind.PAGE, state.query.applied, state.query.appliedSourceScope, state.query.appliedQueryHash,
    )

    private fun showing(query: Query, posts: List<Post>) = SearchUiState(
        query = SearchQueryUiState(draft = query, applied = query, appliedQueryHash = QueryHash.from(query)),
        content = SearchContentUiState(cards = FeedCards(posts), hasExecutedSearch = true, continuation = searchContinuation(more = true, query)),
    )

    private fun success(
        request: SearchRequest,
        posts: List<Post>,
    ) = SearchExecutionResult.Success(
        request.executionKey, request.query, request.sourceScope, posts, emptyList(), searchContinuation(more = false, request.query, request.sourceScope),
    )

    private fun nextPage(
        request: SearchRequest,
        posts: List<Post>,
    ) = SearchPageResult.Success(request.executionKey, posts, emptyList(), searchContinuation(more = false, request.query, request.sourceScope))

    private fun query(tag: String): Query =
        emptySearchQuery(QueryMode.Unified).withIncludeTermsAsRequired(listOf(SearchTerm(tag)))

    private fun post(id: String): Post = Post(
        id = PostId(SourceKey.PIXIV, id),
        preview = ImageRef(url = "https://example.test/$id.jpg", localPath = null, mime = "image/jpeg"),
        full = null,
        pageUrl = null,
        width = 100,
        height = 100,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )
}
