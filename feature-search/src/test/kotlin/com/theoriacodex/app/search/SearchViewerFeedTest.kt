package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.state.SearchErrorUiState
import com.theoriacodex.app.search.state.SearchExecutionUiState
import com.theoriacodex.app.search.state.SearchRequest
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.search.state.emptySearchQuery
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchViewerFeedTest {
    @Test
    fun `the Viewer sees a failed page only while no page is loading`() {
        val pageError = SearchErrorUiState("Could not load more results", SearchRequestKind.PAGE)
        val failed = SearchUiState(content = SearchContentUiState(continuation = searchContinuation(more = true), error = pageError))
        val retrying = failed.copy(
            execution = SearchExecutionUiState(request = SearchRequest(2, SearchRequestKind.PAGE, emptySearchQuery())),
        )
        val rootFailed = failed.copy(content = failed.content.copy(error = pageError.copy(requestKind = SearchRequestKind.REPLACE)))

        assertTrue(failed.viewerFeed().pageFailed)
        assertFalse(retrying.viewerFeed().pageFailed)
        assertTrue(retrying.viewerFeed().loadingMore)
        assertFalse(rootFailed.viewerFeed().pageFailed)
    }

    @Test
    fun `a search with no applied query hash gives the Viewer none`() {
        assertNull(SearchUiState().viewerFeed().queryHash)
    }
}
