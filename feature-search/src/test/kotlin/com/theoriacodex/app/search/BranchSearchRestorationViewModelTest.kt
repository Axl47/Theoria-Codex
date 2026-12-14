package com.theoriacodex.app.search

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.InMemoryQueryRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal class BranchSearchRestorationViewModelTest : SearchViewModelTestFixture() {
    private val pixiv = QueryMode.Source(SourceKey.PIXIV)
    private val opening = SearchAction.ApplyHistoricalQuery(
        Query(pixiv, listOf("opening"), emptyList(), SortMode.NEWEST, null, null),
    )

    @Test fun `a recreated branch restores its temporary scope, edited draft and scroll`() =
        runTest(mainDispatcherRule.dispatcher) {
            val state = SavedStateHandle()
            val adapter = ViewModelSearchAdapter()
            val other = ViewModelSearchAdapter(SourceKey.NHENTAI)
            val scope = SearchSourceScope.fromSources(listOf(SourceKey.PIXIV, SourceKey.NHENTAI))
            val first = viewModel(adapter, state, additionalAdapters = listOf(other), homeSearch = false)
            first.startBranch(opening)
            advanceUntilIdle()
            first.onAction(SearchAction.SelectTemporarySources(scope.explicitSources.toSet()))
            first.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()
            val reset = first.state.value.restoration as SearchRestorationUiState.Restored
            first.onAction(SearchAction.ScrollRestorationApplied(reset.scrollRequestId))
            first.onAction(SearchAction.ScrollChanged(4, 12))
            first.onAction(SearchAction.StageDraftEdit(SearchAction.AddIncludeTerm(SearchTerm("evening"))))
            advanceUntilIdle()
            val before = first.state.value.query
            assertEquals(scope, before.appliedSourceScope)

            val recreated = viewModel(adapter, state, additionalAdapters = listOf(other), homeSearch = false)
            recreated.startBranch(opening)
            restore(recreated)

            val after = recreated.state.value
            assertEquals(before.applied, after.query.applied)
            assertEquals(scope, after.query.appliedSourceScope)
            assertEquals(before.draft, after.query.draft)
            assertEquals(scope, after.query.draftSourceScope)
            assertEquals(SearchScrollState(4, 12), (after.restoration as SearchRestorationUiState.Restored).scrollState)
            assertTrue(after.content.results.isNotEmpty())
        }

    @Test fun `an edit made before any search keeps the opening action from replaying`() =
        runTest(mainDispatcherRule.dispatcher) {
            val state = SavedStateHandle()
            val adapter = ViewModelSearchAdapter()
            val title = SearchAction.StartTitleSearch("original")
            val first = viewModel(adapter, state, homeSearch = false)
            first.startBranch(title)
            advanceUntilIdle()
            first.onAction(SearchAction.StageDraftEdit(SearchAction.AddIncludeTerm(SearchTerm("evening"))))

            val recreated = viewModel(adapter, state, homeSearch = false)
            recreated.startBranch(title)
            restore(recreated)

            assertEquals(listOf("evening"), recreated.state.value.query.draft.includeTags)
            assertEquals(0, adapter.searchCount)
        }

    @Test fun `a branch leaves Home's applied query, scroll and Viewer context alone`() =
        runTest(mainDispatcherRule.dispatcher) {
            val queries = InMemoryQueryRepository()
            val restores = InMemoryUiRestoreRepository()
            val owner = viewModel(
                ViewModelSearchAdapter(), queryRepository = queries, uiRestoreRepository = restores, homeSearch = false,
            )
            owner.startBranch(opening)
            advanceUntilIdle()
            owner.onAction(SearchAction.ScrollChanged(4, 12))
            owner.onAction(SearchAction.OpenResult(owner.state.value.content.results.first().id, owner.state.value.content.results, 0))
            advanceUntilIdle()

            assertEquals(null, queries.observeAppliedQuery(LAST_ACTIVE_QUERY_KEY).first())
            assertEquals(null, restores.getSearchScrollState(owner.state.value.query.appliedQueryHash))
            assertEquals(null, restores.observeViewerLaunchContext().first())
        }

    @Test fun `Home keeps its unsearched draft when settings sync during restoration`() =
        runTest(mainDispatcherRule.dispatcher) {
            val state = SavedStateHandle()
            val queries = InMemoryQueryRepository()
            val adapter = ViewModelSearchAdapter()
            val first = viewModel(adapter, state, queryRepository = queries)
            restore(first)
            first.onAction(SearchAction.ApplyHistoricalQuery(opening.query))
            advanceUntilIdle()
            first.onAction(SearchAction.StageDraftEdit(SearchAction.AddIncludeTerm(SearchTerm("evening"))))

            val recreated = viewModel(adapter, state, queryRepository = queries)
            recreated.onAction(SearchAction.Restore)
            recreated.synchronizeEnvironment(AppSettings())
            advanceUntilIdle()

            assertEquals(listOf("opening", "evening"), recreated.state.value.query.draft.includeTags)
            assertEquals(listOf("opening"), recreated.state.value.query.applied.includeTags)
            assertTrue(recreated.state.value.content.results.isNotEmpty())
        }
}
