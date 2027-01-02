package com.theoriacodex.app.search.state

import com.theoriacodex.app.search.searchContinuation
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchScrollRestorationTest {
    private val pending = SearchRestorationUiState.Restored(SearchScrollState(22, 17), 1L)
    private val state = SearchUiState(restoration = pending,
        content = SearchContentUiState(hasExecutedSearch = true, continuation = searchContinuation(more = true)))

    @Test fun `missing anchor waits for continuation and exhaustion permits empty fallback (ADR 0081)`() {
        assertFalse(state.canApplyScrollRestoration)
        assertTrue(state.copy(content = state.content.copy(continuation = searchContinuation(more = false))).canApplyScrollRestoration)
    }

    @Test fun `loading and failure are not evidence of exhaustion`() {
        val exhausted = state.copy(content = state.content.copy(continuation = searchContinuation(more = false)))
        for (kind in listOf(SearchRequestKind.INITIAL, SearchRequestKind.PAGE)) {
            assertFalse(exhausted.copy(execution = SearchExecutionUiState(SearchRequest(1, kind, emptySearchQuery()))).canApplyScrollRestoration)
        }
        assertFalse(exhausted.copy(content = exhausted.content.copy(hasExecutedSearch = false)).canApplyScrollRestoration)
        assertFalse(exhausted.copy(content = exhausted.content.copy(
            error = SearchErrorUiState("Retry", SearchRequestKind.PAGE),
        )).canApplyScrollRestoration)
    }

    @Test fun `only acknowledged restoration allows scroll persistence (ADR 0081)`() {
        assertFalse(SearchRestorationUiState.NotStarted.allowsScrollPersistence)
        assertFalse(SearchRestorationUiState.Restoring.allowsScrollPersistence)
        assertFalse(SearchRestorationUiState.Failed.allowsScrollPersistence)
        assertFalse(pending.allowsScrollPersistence)
        assertTrue(pending.copy(scrollState = null).allowsScrollPersistence)
    }

    @Test fun `only a request still owed a move has an open id (ADR 0081)`() {
        assertEquals(1L, pending.openScrollRequestId)
        assertEquals(null, pending.copy(scrollState = null).openScrollRequestId)
        assertEquals(null, SearchRestorationUiState.Restoring.openScrollRequestId)
    }

    private fun ready(
        request: SearchRestorationUiState = pending,
        loaded: Int = 40,
        canLoadMore: Boolean = true,
        error: SearchErrorUiState? = null,
    ) = SearchUiState(restoration = request, content = SearchContentUiState(
        cards = FeedCards(List(loaded) { post(it) }), hasExecutedSearch = true, continuation = searchContinuation(more = canLoadMore), error = error,
    ))

    private fun SearchUiState.step(visibilityDecided: Boolean = true, presented: Int = 40, wasShowingPosts: Boolean = false, wasAtTop: Boolean = false) =
        scrollStep(visibilityDecided, presented, wasShowingPosts, wasAtTop)

    private val jump = ScrollStep.Jump(1L, 22, 17)
    private val finish = ScrollStep.Finish(1L)
    private val failure = SearchErrorUiState("Retry", SearchRequestKind.PAGE)
    private val reset = pending.copy(scrollState = SearchScrollState(0, 0), resetToTop = true)

    @Test fun `no open request waits`() {
        for (closed in listOf(SearchRestorationUiState.NotStarted, pending.copy(scrollState = null))) {
            assertEquals(ScrollStep.Wait, ready(closed).step())
            assertFalse(ready(closed).canApplyScrollRestoration)
        }
        val notRestored = ready(SearchRestorationUiState.NotStarted)
        assertEquals(ScrollStep.Wait, notRestored.scrollStepAfterJump(reachedTarget = true, canScrollForward = true))
    }

    @Test fun `unfinished or loading search waits even for a reset to top (ADR 0081)`() {
        for (request in listOf(pending, reset)) {
            assertEquals(ScrollStep.Wait, ready(request).let { it.copy(content = it.content.copy(hasExecutedSearch = false)) }.step())
            for (kind in listOf(SearchRequestKind.INITIAL, SearchRequestKind.PAGE)) {
                val loading = ready(request).copy(execution = SearchExecutionUiState(SearchRequest(1, kind, emptySearchQuery())))
                assertEquals(ScrollStep.Wait, loading.step())
            }
        }
    }

    @Test fun `reset to top jumps despite a showing failure, an unloaded anchor page or pending duration lookups`() {
        val top = ScrollStep.Jump(1L, 0, 0)
        assertEquals(top, ready(reset, error = failure).step())
        assertEquals(top, ready(reset, loaded = 0).step(presented = 1))
        assertEquals(top, ready(reset).step(visibilityDecided = false))
    }

    @Test fun `a refresh returns only a grid that was at the top, and may do so on its first partial answer (ADR 0082)`() {
        val top = ScrollStep.Jump(1L, 0, 0)
        val refreshed = ready(reset.copy(onlyFromTop = true))
        val request = SearchRequest(1, SearchRequestKind.RETRY, emptySearchQuery())
        fun running(request: SearchRequest) = refreshed.copy(execution = SearchExecutionUiState(request))

        assertEquals(top, refreshed.step(wasAtTop = true))
        assertEquals(finish, refreshed.step(wasAtTop = false))
        assertEquals(ScrollStep.Wait, running(request).step(wasAtTop = true))
        assertEquals(top, running(request.copy(shownQuery = request.query)).step(wasAtTop = true))
    }

    @Test fun `showing failure waits even when no more pages can load (ADR 0081)`() {
        assertEquals(ScrollStep.Wait, ready(error = failure, canLoadMore = false).step())
    }

    @Test fun `unloaded anchor waits for more pages and jumps once results are exhausted (ADR 0081)`() {
        assertEquals(ScrollStep.Wait, ready(loaded = 20).step(presented = 20))
        assertEquals(ScrollStep.Wait, ready(loaded = 22).step(presented = 22))
        assertEquals(jump, ready(loaded = 23).step(presented = 23))
        assertEquals(jump, ready(loaded = 20, canLoadMore = false).step(presented = 20))
    }

    @Test fun `undecided anchor visibility waits (ADR 0081)`() {
        assertEquals(ScrollStep.Wait, ready().step(visibilityDecided = false))
    }

    @Test fun `nothing presented finishes without moving`() {
        assertEquals(finish, ready().step(presented = 0))
    }

    @Test fun `keep-live request leaves a grid that was showing posts alone and still jumps one that was not (ADR 0081)`() {
        val keepLive = pending.copy(keepLiveGrid = true)
        assertEquals(finish, ready(keepLive).step(wasShowingPosts = true))
        assertEquals(jump, ready(keepLive).step(wasShowingPosts = false))
        assertEquals(jump, ready().step(wasShowingPosts = true))
    }

    @Test fun `ready request jumps to the anchor with a negative offset floored at zero`() {
        assertEquals(jump, ready().step())
        assertEquals(ScrollStep.Jump(1L, 22, 0), ready(pending.copy(scrollState = SearchScrollState(22, -5))).step())
    }

    @Test fun `a jump finishes once it reached the target, left room to scroll or exhausted results, and otherwise waits for the next page (ADR 0081)`() {
        assertEquals(finish, ready().scrollStepAfterJump(reachedTarget = true, canScrollForward = false))
        assertEquals(finish, ready().scrollStepAfterJump(reachedTarget = false, canScrollForward = true))
        assertEquals(finish, ready(canLoadMore = false).scrollStepAfterJump(reachedTarget = false, canScrollForward = false))
        assertEquals(ScrollStep.Wait, ready().scrollStepAfterJump(reachedTarget = false, canScrollForward = false))
    }

    @Test fun `keep-live request that arrived on a grid without posts retries a jump that stopped short`() {
        val keepLive = ready(pending.copy(keepLiveGrid = true))
        assertEquals(jump, keepLive.step(wasShowingPosts = false))
        assertEquals(ScrollStep.Wait, keepLive.scrollStepAfterJump(reachedTarget = false, canScrollForward = false))
        assertEquals(jump, ready(pending.copy(keepLiveGrid = true), loaded = 60).step(presented = 60, wasShowingPosts = false))
    }

    private fun post(index: Int) = Post(
        id = PostId(SourceKey.PIXIV, "post-$index"),
        preview = ImageRef(url = null, localPath = null, mime = null),
        full = null,
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )
}
