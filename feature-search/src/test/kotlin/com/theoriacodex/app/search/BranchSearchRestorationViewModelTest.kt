package com.theoriacodex.app.search

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.InMemoryQueryRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.repository.UiRestoreRepository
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
        Query(pixiv, listOf("opening"), emptyList(), SortMode.NEWEST, null),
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

    @Test fun `Home brings back a search of several sources after process death, and a normal launch does not (ADR 0139)`() =
        runTest(mainDispatcherRule.dispatcher) {
            val state = SavedStateHandle()
            val queries = InMemoryQueryRepository()
            val restores = InMemoryUiRestoreRepository()
            val scope = SearchSourceScope.fromSources(listOf(SourceKey.PIXIV, SourceKey.NHENTAI))
            fun home(saved: SavedStateHandle) = viewModel(
                ViewModelSearchAdapter(), saved, additionalAdapters = listOf(ViewModelSearchAdapter(SourceKey.NHENTAI)),
                queryRepository = queries, uiRestoreRepository = restores,
            )
            val first = home(state)
            restore(first)
            first.onAction(SearchAction.ApplyHistoricalQuery(opening.query))
            advanceUntilIdle()
            first.onAction(SearchAction.SelectTemporarySources(scope.explicitSources.toSet()))
            first.onAction(SearchAction.AddIncludeTerm(SearchTerm("group")))
            first.onAction(SearchAction.ApplyDraft)
            advanceUntilIdle()
            first.onAction(SearchAction.StageDraftEdit(SearchAction.AddIncludeTerm(SearchTerm("evening"))))
            val before = first.state.value.query
            assertEquals(scope, before.appliedSourceScope)

            val recreated = home(state)
            restore(recreated)
            val after = recreated.state.value
            assertEquals(before.applied, after.query.applied)
            assertEquals(scope, after.query.appliedSourceScope)
            assertEquals(before.draft, after.query.draft)
            assertEquals(scope, after.query.draftSourceScope)
            assertTrue(after.content.results.isNotEmpty())

            val launched = home(SavedStateHandle())
            restore(launched)
            assertEquals(opening.query, launched.state.value.query.applied)
            assertEquals(SearchSourceScope.Single(SourceKey.PIXIV), launched.state.value.query.appliedSourceScope)
        }

    @Test fun `Home keeps the newer one-source search that finished after its screen was last saved (ADR 0139)`() =
        runTest(mainDispatcherRule.dispatcher) {
            val several = SearchSourceScope.fromSources(listOf(SourceKey.PIXIV, SourceKey.NHENTAI))
            for (shownScope in listOf(SearchSourceScope.Single(SourceKey.PIXIV), several)) {
                val state = SavedStateHandle()
                val queries = InMemoryQueryRepository()
                fun home(saved: SavedStateHandle) = viewModel(
                    ViewModelSearchAdapter(), saved, additionalAdapters = listOf(ViewModelSearchAdapter(SourceKey.NHENTAI)),
                    queryRepository = queries,
                )
                val first = home(state)
                restore(first)
                val shown = if (shownScope == several) opening.query.copy(mode = QueryMode.Unified) else opening.query
                first.onAction(SearchAction.ApplyHistoricalQuery(shown, shownScope))
                advanceUntilIdle()
                assertEquals(shownScope, first.state.value.query.appliedSourceScope)
                val newer = Query(pixiv, listOf("newer"), emptyList(), SortMode.NEWEST, null)
                first.onAction(SearchAction.ApplyHistoricalQuery(newer))
                val lastSaved = SavedStateHandle(state.keys().associateWith { state.get<Any>(it) })
                advanceUntilIdle()

                val recreated = home(lastSaved)
                restore(recreated)

                assertEquals(newer, recreated.state.value.query.applied)
                assertEquals(SearchSourceScope.Single(SourceKey.PIXIV), recreated.state.value.query.appliedSourceScope)
            }
        }

    @Test fun `tags picked before Search is restored join the saved search and the draft not yet searched (ADR 0139)`() =
        runTest(mainDispatcherRule.dispatcher) {
            for (searchesAtOnce in listOf(false, true)) {
                val state = SavedStateHandle()
                val queries = InMemoryQueryRepository()
                val adapter = ViewModelSearchAdapter()
                val first = viewModel(adapter, state, queryRepository = queries)
                restore(first)
                first.onAction(SearchAction.ApplyHistoricalQuery(opening.query))
                advanceUntilIdle()
                first.onAction(SearchAction.StageDraftEdit(SearchAction.AddIncludeTerm(SearchTerm("evening"))))
                val before = adapter.searchCount

                val reopened = viewModel(adapter, state, queryRepository = queries)
                reopened.onAction(SearchAction.AddIncludeTerm(SearchTerm("blue")))
                if (searchesAtOnce) reopened.onAction(SearchAction.ApplyDraft)
                reopened.onAction(SearchAction.Resume)
                reopened.onAction(SearchAction.Restore)
                advanceUntilIdle()

                val query = reopened.state.value.query
                assertEquals(listOf("opening", "evening", "blue"), query.draft.includeTags)
                assertEquals(query.draft, query.applied)
                assertEquals(before + 1, adapter.searchCount)
            }
        }

    @Test fun `a tag staged before Search is restored keeps the draft not yet searched and waits for Search (ADR 0139)`() =
        runTest(mainDispatcherRule.dispatcher) {
            val state = SavedStateHandle()
            val queries = InMemoryQueryRepository()
            val first = viewModel(ViewModelSearchAdapter(), state, queryRepository = queries)
            restore(first)
            first.onAction(SearchAction.ApplyHistoricalQuery(opening.query))
            advanceUntilIdle()

            val reopened = viewModel(ViewModelSearchAdapter(), state, queryRepository = queries)
            reopened.onAction(SearchAction.StageDraftEdit(SearchAction.AddIncludeTerm(SearchTerm("blue"))))
            restore(reopened)
            assertEquals(listOf("opening", "blue"), reopened.state.value.query.draft.includeTags)
            assertEquals(listOf("opening"), reopened.state.value.query.applied.includeTags)

            reopened.onAction(SearchAction.Resume)
            advanceUntilIdle()
            assertEquals(listOf("opening", "blue"), reopened.state.value.query.applied.includeTags)
        }

    @Test fun `every tag picked while a cold start restores Search joins the saved search (ADR 0139)`() =
        runTest(mainDispatcherRule.dispatcher) {
            val queries = InMemoryQueryRepository()
            val first = viewModel(ViewModelSearchAdapter(), queryRepository = queries)
            restore(first)
            first.onAction(SearchAction.ApplyHistoricalQuery(opening.query))
            advanceUntilIdle()

            lateinit var reopened: SearchViewModel
            val restores = object : UiRestoreRepository by InMemoryUiRestoreRepository() {
                override suspend fun getSearchScrollState(queryHash: String): SearchScrollState? {
                    reopened.onAction(SearchAction.AddIncludeTerm(SearchTerm("wide")))
                    return null
                }
            }
            reopened = viewModel(ViewModelSearchAdapter(), queryRepository = queries, uiRestoreRepository = restores)
            reopened.onAction(SearchAction.AddIncludeTerm(SearchTerm("blue")))
            restore(reopened)

            assertEquals(listOf("opening", "blue", "wide"), reopened.state.value.query.applied.includeTags)
        }
}
