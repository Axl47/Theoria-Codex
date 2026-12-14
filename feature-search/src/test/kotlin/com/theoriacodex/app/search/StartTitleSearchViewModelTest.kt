package com.theoriacodex.app.search

import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchEffect
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.lifecycle.SavedStateHandle
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class StartTitleSearchViewModelTest : SearchViewModelTestFixture() {
    private val pixiv = QueryMode.Source(SourceKey.PIXIV)

    @Test fun `recreating a branch keeps its edited search instead of replaying the original title`() =
        runTest(mainDispatcherRule.dispatcher) {
            val state = SavedStateHandle()
            val source = ViewModelSearchAdapter()
            val initial = SearchAction.StartTitleSearch("original")
            val first = viewModel(source, savedState = state, homeSearch = false)
            first.startBranch(initial)
            advanceUntilIdle()
            val edited = Query(pixiv, listOf("evening"), emptyList(), SortMode.NEWEST, null, null)
            first.onAction(SearchAction.ApplyHistoricalQuery(edited))
            advanceUntilIdle()

            val recreated = viewModel(source, savedState = state, homeSearch = false)
            recreated.startBranch(initial)
            restore(recreated)
            assertEquals(edited, recreated.state.value.query.applied)
            assertEquals(edited, recreated.state.value.query.draft)
            assertTrue(recreated.state.value.suggestions.input.isBlank())
        }

    @Test fun `a title starts an empty unified draft with the title typed, opens the composer and runs nothing`() =
        runTest(mainDispatcherRule.dispatcher) {
            val adapter = ViewModelSearchAdapter()
            val owner = viewModel(adapter)
            val effects = mutableListOf<SearchEffect>()
            backgroundScope.launch { owner.effects.collect { effects += it } }
            restore(owner)
            owner.onAction(SearchAction.ApplyTagSearch(listOf(SearchTermGroup.single(SearchTerm("other"))), mode = pixiv))
            advanceUntilIdle()
            val searches = adapter.searchCount

            owner.onAction(SearchAction.StartTitleSearch("chainsaw man"))
            advanceUntilIdle()

            val query = owner.state.value.query
            assertEquals(QueryMode.Unified, query.draft.mode)
            assertEquals(SearchSourceScope.GlobalUnified, query.draftSourceScope)
            assertTrue(query.draft.includeTags.isEmpty())
            assertEquals("chainsaw man", owner.state.value.suggestions.input)
            assertEquals(listOf("other"), query.applied.includeTags)
            assertEquals(listOf(SearchEffect.OpenComposer), effects)
            assertEquals(searches, adapter.searchCount)
        }

    @Test fun `a title replaces a scheduled live search and leaves saved-search editing`() =
        runTest(mainDispatcherRule.dispatcher) {
            val adapter = ViewModelSearchAdapter()
            val owner = viewModel(adapter)
            restore(owner)
            val saved = Query(pixiv, listOf("landscape"), emptyList(), SortMode.NEWEST, null, null)
            owner.onAction(SearchAction.EditSavedSearch("evening", saved, SearchSourceScope.fromQuery(saved)))
            advanceUntilIdle()
            assertEquals("evening", owner.state.value.editingSavedSearchId)
            owner.onAction(SearchAction.AddIncludeTerm(SearchTerm("scheduled")))
            val searches = adapter.searchCount

            owner.onAction(SearchAction.StartTitleSearch("chainsaw man"))
            advanceUntilIdle()

            assertEquals(null, owner.state.value.editingSavedSearchId)
            assertTrue(owner.state.value.query.draft.includeTags.isEmpty())
            assertEquals(searches, adapter.searchCount)
        }

    @Test fun `a title sent before the screen is restored waits for restoration, then does the same`() =
        runTest(mainDispatcherRule.dispatcher) {
            val adapter = ViewModelSearchAdapter()
            val owner = viewModel(adapter)
            val effects = mutableListOf<SearchEffect>()
            backgroundScope.launch { owner.effects.collect { effects += it } }

            owner.onAction(SearchAction.StartTitleSearch("chainsaw man"))
            advanceUntilIdle()

            assertTrue(owner.state.value.restoration is SearchRestorationUiState.Restored)
            assertEquals(QueryMode.Unified, owner.state.value.query.draft.mode)
            assertEquals("chainsaw man", owner.state.value.suggestions.input)
            assertTrue(SearchEffect.OpenComposer in effects)
            assertFalse(owner.state.value.content.hasExecutedSearch)
            assertEquals(0, adapter.searchCount)
        }
}
