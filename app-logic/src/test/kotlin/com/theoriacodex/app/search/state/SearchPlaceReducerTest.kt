package com.theoriacodex.app.search.state

import com.theoriacodex.app.feed.FeedCursor
import com.theoriacodex.app.search.SearchContinuation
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
        val state = showing(shown.query, listOf(post("one"))).let {
            it.copy(execution = it.execution.copy(continuation = continuation(shown, more = true)))
        }

        val cancelled = state.reduce(SearchStateChange.BeginRequest(root(2L, query("other"))))
            .reduce(SearchStateChange.RequestCancelled(2L))

        assertEquals(state.execution.continuation, cancelled.execution.continuation)
        assertFalse(cancelled.hasPendingChanges)
    }


    @Test
    fun `early results left by a cancelled search stay pending until a search completes`() {
        val early = root(1L, query("early"))
        val cancelled = showing(query("shown"), listOf(post("one"))).let {
            it.copy(query = it.query.copy(draft = early.query), execution = it.execution.copy(continuation = continuation(root(9L, query("shown")), more = true)))
        }.reduce(SearchStateChange.BeginRequest(early))
            .reduce(SearchStateChange.PartialResult(1L, success(early, listOf(post("first")))))
            .reduce(SearchStateChange.RequestCancelled(1L))

        assertNull(cancelled.execution.continuation)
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
        val first = showing(shown.query, listOf(post("one"))).let {
            it.copy(execution = it.execution.copy(continuation = continuation(shown, more = true)))
        }
        val loading = first.reduce(SearchStateChange.BeginRequest(page(2L, first)))

        val early = loading.reduce(SearchStateChange.PagePartial(2L, listOf(post("two"))))
        val stale = loading.reduce(SearchStateChange.PagePartial(1L, listOf(post("two"))))
        val cancelled = early.reduce(SearchStateChange.RequestCancelled(2L))
        val finished = early.reduce(SearchStateChange.PageResult(2L, nextPage(shown, listOf(post("two"), post("late")))))

        assertEquals(listOf("one", "two"), early.content.results.map { it.id.sourcePostId })
        assertEquals(2L, early.execution.activeRequestId)
        assertEquals(first.execution.continuation, early.execution.continuation)
        assertEquals(loading, stale)
        assertEquals(first.execution.continuation, cancelled.execution.continuation)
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
        content = SearchContentUiState(cards = FeedCards(posts), hasExecutedSearch = true, canLoadMore = true),
    )

    private fun continuation(request: SearchRequest, more: Boolean) = SearchContinuation(
        executionKey = request.executionKey,
        sourceScope = request.sourceScope,
        enabledSources = emptySet(),
        availableSources = emptyList(),
        cursor = FeedCursor(request.query, pageTokens = mapOf(SourceKey.PIXIV to "next".takeIf { more })),
    )

    private fun success(
        request: SearchRequest,
        posts: List<Post>,
    ) = SearchExecutionResult.Success(
        request.executionKey, request.query, request.sourceScope, posts, emptyList(), continuation(request, more = false),
    )

    private fun nextPage(
        request: SearchRequest,
        posts: List<Post>,
    ) = SearchPageResult.Success(request.executionKey, posts, emptyList(), continuation(request, more = false))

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
