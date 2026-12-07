package com.theoriacodex.app.search.state

import com.theoriacodex.app.search.SearchInitialization
import com.theoriacodex.app.search.UNIFIED_SOURCE_TERMS_REMOVED_MESSAGE
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.QueryHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchStateContractTest {
    @Test
    fun `restoring keeps the notice that stored source terms were removed (ADR 0079)`() {
        val query = emptySearchQuery().withIncludeTermsAsRequired(listOf(SearchTerm("landscape")))
        val initialization = SearchInitialization(
            query = query,
            sourceScope = SearchSourceScope.GlobalUnified,
            appliedByMode = emptyMap(),
            availableSources = listOf(SourceKey.PIXIV),
            hasExecutedSearch = true,
            validationMessage = UNIFIED_SOURCE_TERMS_REMOVED_MESSAGE,
        )

        val restored = SearchStateReducer.restore(initialization, "hash")

        assertEquals(UNIFIED_SOURCE_TERMS_REMOVED_MESSAGE, restored.query.validationMessage)
        assertEquals(query, restored.query.draft)
        assertEquals(query, restored.query.applied)
        val redrafted = SearchDraftReducer.restoreDraft(restored, restored.query.draft).state
        assertEquals(UNIFIED_SOURCE_TERMS_REMOVED_MESSAGE, redrafted.query.validationMessage)
    }

    @Test
    fun `reset availability follows clearable draft content rather than pending edits`() {
        val empty = emptySearchQuery(QueryMode.Source(SourceKey.PIXIV))
        val tagged = empty.withIncludeTermsAsRequired(listOf(SearchTerm("landscape")))
        val restored = SearchUiState(query = SearchQueryUiState(draft = tagged, applied = tagged))
        assertFalse(restored.hasPendingChanges)
        assertTrue(restored.canResetDraft)

        val cleared = SearchDraftReducer.clearDraft(restored).state
        assertTrue(cleared.hasPendingChanges)
        assertFalse(cleared.canResetDraft)
        assertTrue(cleared.copy(suggestions = SearchSuggestionsUiState(input = "sky")).canResetDraft)
        assertTrue(cleared.copy(query = cleared.query.copy(draft = empty.copy(sort = SortMode.POPULAR))).canResetDraft)
        assertFalse(SearchUiState().canResetDraft)
    }

    @Test
    fun `resolved posts replace canonical members once while preserving order and query state`() {
        val first = post("first")
        val second = post("second")
        val resolved = first.copy(title = "Resolved title")
        val state = SearchUiState(
            query = SearchQueryUiState(appliedQueryHash = "active"),
            content = SearchContentUiState(results = listOf(first, second), displayVersion = 4, canLoadMore = true),
        )

        val updated = state.withResolvedPosts("active", listOf(first.copy(title = "Earlier"), post("absent"), resolved))

        assertEquals(listOf(resolved, second), updated.content.results)
        assertEquals(5, updated.content.displayVersion)
        assertTrue(updated.content.canLoadMore)
        assertSame(state.query, updated.query)
        assertSame(state.execution, updated.execution)
        assertSame(state.restoration, updated.restoration)
    }

    @Test
    fun `stale empty unknown and equal post resolutions retain the same render state`() {
        val original = post("present")
        val state = SearchUiState(
            query = SearchQueryUiState(appliedQueryHash = "active"),
            content = SearchContentUiState(results = listOf(original)),
        )

        assertSame(state, state.withResolvedPosts("stale", listOf(original.copy(title = "Wrong query"))))
        assertSame(state, state.withResolvedPosts("active", emptyList()))
        assertSame(state, state.withResolvedPosts("active", listOf(post("absent"))))
        assertSame(state, state.withResolvedPosts("active", listOf(original.copy())))
    }

    @Test
    fun `source scope distinguishes global single and canonical temporary selections`() {
        assertEquals(
            SearchSourceScope.GlobalUnified,
            SearchSourceScope.fromSources(emptyList()),
        )
        assertEquals(
            SearchSourceScope.Single(SourceKey.PIXIV),
            SearchSourceScope.fromSources(listOf(SourceKey.PIXIV)),
        )
        assertEquals(
            SearchSourceScope.Temporary(listOf(SourceKey.GELBOORU, SourceKey.PIXIV)),
            SearchSourceScope.fromSources(listOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.PIXIV)),
        )
    }

    @Test
    fun `selection-only edits count as pending changes`() {
        val applied = query("same")
        val state = SearchUiState(
            query = SearchQueryUiState(
                draft = applied,
                applied = applied,
                draftSourceScope = SearchSourceScope.Temporary(
                    listOf(SourceKey.GELBOORU, SourceKey.PIXIV),
                ),
                appliedSourceScope = SearchSourceScope.GlobalUnified,
            ),
        )

        assertTrue(state.hasPendingChanges)
    }

    @Test
    fun `viewer action emits navigation context without platform handles`() {
        val first = post("viewer-one")
        val second = post("viewer-two")
        val applied = query("viewer")
        val state = SearchUiState(
            query = SearchQueryUiState(
                draft = applied,
                applied = applied,
                appliedQueryHash = QueryHash.from(applied),
            ),
            content = SearchContentUiState(results = listOf(first, second)),
        )

        val reduction = SearchStateReducer.reduce(
            state,
            SearchAction.OpenResult(
                postId = second.id,
                visibleResults = listOf(first, second),
                scrollOffsetHint = 44,
            ),
        )

        val effect = reduction.effects.single() as SearchEffect.OpenViewer
        assertEquals(listOf(first, second), effect.posts)
        assertEquals(1, effect.context.startIndex)
        assertEquals(44, effect.context.scrollOffsetHint)
        assertEquals(QueryHash.from(applied), effect.context.queryHash)
        assertEquals(ViewerStreamSource.SEARCH, effect.context.streamSource)
    }

    @Test
    fun `Play opens the first visible result of its own request once, waits while hidden results leave pages that load by themselves, and opens nothing when the request was replaced, never armed or found nothing`() {
        val first = post("first")
        val second = post("second")
        val done = SearchUiState(playRequestId = 7L, execution = SearchExecutionUiState(lastCompletedRequestId = 7L))
        val waiting = SearchUiState(playRequestId = 7L, execution = SearchExecutionUiState(request = SearchRequest(7L, SearchRequestKind.REPLACE, emptySearchQuery())))
        fun begin(state: SearchUiState, kind: SearchRequestKind) = SearchStateReducer.reduce(state, SearchStateChange.BeginRequest(SearchRequest(8L, kind, emptySearchQuery()))).state
        fun play(state: SearchUiState, posts: List<Post> = listOf(first, second)) = SearchStateReducer.play(state, SearchAction.PlayResults(posts, SearchVisibilityFilters()))

        val played = play(done)
        val pageAfter = play(begin(done, SearchRequestKind.PAGE).copy(execution = SearchExecutionUiState(lastCompletedRequestId = 8L)))
        val replaced = play(begin(done, SearchRequestKind.REPLACE))
        val unarmed = play(SearchUiState())
        val empty = play(done, emptyList())
        val allHidden = play(done.copy(content = SearchContentUiState(canLoadMore = true)), emptyList())
        val paused = SearchStateReducer.play(done.copy(content = SearchContentUiState(canLoadMore = true)), SearchAction.PlayResults(emptyList(), SearchVisibilityFilters(), pagingPaused = true))
        val staleHidden = play(done.copy(playRequestId = 9L, content = SearchContentUiState(canLoadMore = true)), emptyList())
        val manual = SearchStateReducer.reduce(waiting, SearchAction.OpenResult(second.id, listOf(first, second), 0))

        val effect = played.effects.single() as SearchEffect.OpenViewer
        assertTrue(effect.startsChannel)
        assertEquals(0, effect.context.startIndex)
        assertTrue("a later page of the same search keeps the Play", (pageAfter.effects.single() as SearchEffect.OpenViewer).startsChannel)
        assertTrue(waiting.playWaiting)
        assertEquals(listOf(null, null, null, null, null), listOf(played, replaced, unarmed, empty, manual).map { it.state.playRequestId })
        assertTrue(replaced.effects.isEmpty() && unarmed.effects.isEmpty() && empty.effects.isEmpty())
        assertFalse((manual.effects.single() as SearchEffect.OpenViewer).startsChannel)
        assertEquals("hidden results with more pages keep the Play", 7L, allHidden.state.playRequestId)
        assertTrue(allHidden.effects.isEmpty())
        assertEquals("paging that waits for Continue ends the Play", null, paused.state.playRequestId)
        assertEquals("a Play whose request never completed ends even with more pages", null, staleHidden.state.playRequestId)
    }

    @Test
    fun `opening a result closes an open scroll request and a missing result leaves it open (ADR 0081)`() {
        val shown = post("shown")
        val pending = SearchRestorationUiState.Restored(false, SearchScrollState(22, 17), 1L, resetToTop = true)
        val state = SearchUiState(restoration = pending)

        val opened = SearchStateReducer.reduce(state, SearchAction.OpenResult(shown.id, listOf(shown), 0))
        val missing = SearchStateReducer.reduce(state, SearchAction.OpenResult(post("gone").id, listOf(shown), 0))

        assertTrue(opened.effects.single() is SearchEffect.OpenViewer)
        assertEquals(SearchRestorationUiState.Restored(false, null, 1L), opened.state.restoration)
        assertEquals(pending, missing.state.restoration)
    }

    @Test
    fun `restoration transitions are explicit and preserve search content`() {
        val result = post("restored")
        val initial = SearchUiState(content = SearchContentUiState(results = listOf(result)))

        val restoring = SearchStateReducer.reduce(
            initial,
            SearchStateChange.BeginRestoration,
        ).state
        val restored = SearchStateReducer.reduce(
            restoring,
            SearchStateChange.RestorationCompleted(
                restoredQuery = true,
                scrollState = SearchScrollState(2, 8),
            ),
        ).state
        val failed = SearchStateReducer.reduce(
            restored,
            SearchStateChange.RestorationFailed("restore failed"),
        ).state

        assertEquals(SearchRestorationUiState.Restoring, restoring.restoration)
        assertEquals(
            SearchRestorationUiState.Restored(
                restoredQuery = true,
                scrollState = SearchScrollState(2, 8),
                scrollRequestId = 1L,
            ),
            restored.restoration,
        )

        assertEquals(SearchRestorationUiState.Failed("restore failed"), failed.restoration)
        assertEquals(listOf(result), failed.content.results)
    }

    @Test
    fun `scroll restoration is one shot and stale acknowledgements cannot clear reentry requests`() {
        val restored = SearchUiState(
            restoration = SearchRestorationUiState.Restored(
                restoredQuery = true,
                scrollState = SearchScrollState(2, 8),
                scrollRequestId = 1L,
            ),
        )
        val applied = SearchStateReducer.reduce(
            restored,
            SearchStateChange.ScrollRestorationApplied(requestId = 1L),
        ).state
        val reentered = SearchStateReducer.reduce(
            applied,
            SearchStateChange.RouteEntryScrollRestorationRequested(SearchScrollState(7, 24)),
        ).state
        val staleAcknowledgement = SearchStateReducer.reduce(
            reentered,
            SearchStateChange.ScrollRestorationApplied(requestId = 1L),
        ).state
        val reapplied = SearchStateReducer.reduce(
            staleAcknowledgement,
            SearchStateChange.ScrollRestorationApplied(requestId = 2L),
        ).state

        assertEquals(
            SearchRestorationUiState.Restored(
                restoredQuery = true,
                scrollState = null,
                scrollRequestId = 1L,
            ),
            applied.restoration,
        )
        assertEquals(
            SearchRestorationUiState.Restored(
                restoredQuery = true,
                scrollState = SearchScrollState(7, 24),
                scrollRequestId = 2L,
            ),
            reentered.restoration,
        )
        assertSame(reentered, staleAcknowledgement)
        assertEquals(
            SearchRestorationUiState.Restored(
                restoredQuery = true,
                scrollState = null,
                scrollRequestId = 2L,
            ),
            reapplied.restoration,
        )
    }

    @Test
    fun `a keep-live request never replaces a pending move but an explicit move does (ADR 0081)`() {
        val pending = SearchUiState(
            restoration = SearchRestorationUiState.Restored(
                restoredQuery = true,
                scrollState = SearchScrollState(2, 8),
                scrollRequestId = 1L,
            ),
        )

        val keptLive = SearchStateReducer.reduce(
            pending,
            SearchStateChange.RouteEntryScrollRestorationRequested(SearchScrollState(7, 24), keepLiveGrid = true),
        ).state
        val moved = SearchStateReducer.reduce(
            pending,
            SearchStateChange.RouteEntryScrollRestorationRequested(SearchScrollState(7, 24)),
        ).state

        assertSame(pending, keptLive)
        assertEquals(
            SearchRestorationUiState.Restored(
                restoredQuery = true,
                scrollState = SearchScrollState(7, 24),
                scrollRequestId = 2L,
            ),
            moved.restoration,
        )
    }

    @Test
    fun `a restored stored search counts as settled only when it had run (ADR 0081)`() {
        fun initialization(executed: Boolean) = SearchInitialization(
            query = query("stored"),
            sourceScope = SearchSourceScope.GlobalUnified,
            appliedByMode = emptyMap(),
            availableSources = emptyList(),
            hasExecutedSearch = executed,
        )

        val ran = SearchStateReducer.restore(initialization(true), "hash")
        val neverRan = SearchStateReducer.restore(initialization(false), "")

        assertEquals(SearchHistoryEntry(query("stored"), SearchSourceScope.GlobalUnified), ran.history.current)
        assertNull(neverRan.history.current)
    }

    private fun query(tag: String): Query {
        return emptySearchQuery().withIncludeTermsAsRequired(listOf(SearchTerm(tag))).copy(sort = SortMode.POPULAR)
    }

    private fun post(id: String): Post {
        return Post(
            id = PostId(SourceKey.PIXIV, id),
            preview = ImageRef(
                url = "https://example.test/$id.jpg",
                localPath = null,
                mime = "image/jpeg",
            ),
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
}
