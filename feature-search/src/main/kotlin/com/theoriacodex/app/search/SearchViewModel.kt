package com.theoriacodex.app.search

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.flow.emptyFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.search.state.appliedHistoryEntry
import com.theoriacodex.app.feed.CachedFirstPage
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchDraftReducer
import com.theoriacodex.app.search.state.SearchDraftReduction
import com.theoriacodex.app.search.state.SearchEffect
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchStateChange
import com.theoriacodex.app.search.state.SearchStateReducer
import com.theoriacodex.app.search.state.SearchSuggestionsUiState
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.search.state.reconciledWith
import com.theoriacodex.app.search.state.allowsScrollPersistence
import com.theoriacodex.app.search.state.openScrollRequestId
import com.theoriacodex.app.search.state.withResolvedPosts
import com.theoriacodex.app.search.state.withSuggestionInput
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.app.related.RelatedPostsDiagnostics
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.related.relatedViewerContext
import com.theoriacodex.app.related.requestOrNull
import com.theoriacodex.app.ui.state.RouteStateOwner
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.SourceRuntimeSettings
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

class SearchViewModel internal constructor(
    private val coordinator: SearchCoordinator,
    private val persistence: SearchPersistence,
    private val executionService: SearchExecutionService = coordinator,
    private val relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
    private val suggestionDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val autocompleteDelayMs: Long = DEFAULT_AUTOCOMPLETE_DELAY_MS,
    private val rootRequestTimeoutMs: Long = DEFAULT_ROOT_REQUEST_TIMEOUT_MS,
    reconnections: Flow<Unit> = emptyFlow(),
    liveSearchDelays: LiveSearchDelays = LiveSearchDelays(),
    relatedPostsLog: (String) -> Unit = {},
) : ViewModel(), RouteStateOwner<SearchUiState, SearchAction, SearchEffect>, ViewerFeedOwner {
    private val mutableState = MutableStateFlow(initialSearchState(coordinator.availableSources))
    private val effectChannel = Channel<SearchEffect>(capacity = Channel.BUFFERED)
    private val relatedDiagnostics = RelatedPostsDiagnostics("Search", this, relatedPostsLog)
    private val relatedPosts = searchRelatedPosts(viewModelScope, relatedPostsLoader, mutableState, relatedDiagnostics)

    override val state: StateFlow<SearchUiState> = mutableState.asStateFlow()
    override val effects: Flow<SearchEffect> = effectChannel.receiveAsFlow()
    override val streamSource = ViewerStreamSource.SEARCH
    override val viewerFeed: ViewerFeedSnapshot get() = mutableState.value.viewerFeed()
    override val viewerFeedChanges: Flow<ViewerFeedSnapshot> = mutableState.map { it.viewerFeed() }.distinctUntilChanged()
    override val related: RelatedPostsRouteController get() = relatedPosts

    private val restoring = SoleJob(viewModelScope)
    private var pendingRootSearch: (() -> Unit)? = null
    private var draftStaged = false
    private val editsBeforeRestoration = mutableListOf<SearchAction.DraftEdit>()
    private var firstSearchSuperseded = false
    private var latestEnvironmentSettings: AppSettings? = null
    private var runtime: SourceRuntimeSettings? = null
    private val suggestionRefresh =
        SearchSuggestionRefresher(
            viewModelScope, mutableState, coordinator, suggestionDispatcher, autocompleteDelayMs,
            activeProfileId = { latestEnvironmentSettings?.activeProfileId },
        )
    private val liveSearch = LiveSearchScheduler(
        viewModelScope, liveSearchDelays,
        onWaitingChanged = { waiting ->
            val current = mutableState.value
            mutableState.value = current.copy(execution = current.execution.copy(liveSearchWaiting = waiting))
        },
    ) { requests.runDraft(liveKind(), SearchAcceptance.Live) }
    private val settlement = SearchSettlement(mutableState, viewModelScope) { executionService.recordAcceptedSearch(it) }
    private val requests: SearchRequestRunner = SearchRequestRunner(
        viewModelScope, mutableState, executionService, persistence, settlement, rootRequestTimeoutMs,
        sourcesFor = ::sourcesFor,
        reduce = ::reduce,
    ) { relatedResetReason ->
        relatedPosts.clear(relatedResetReason)
        liveSearch.cancel()
        firstSearchSuperseded = false
    }
    init {
        relatedDiagnostics.record("owner created", mutableState.value.relatedPosts)
        addCloseable("related-posts-diagnostics", java.io.Closeable {
            relatedDiagnostics.record("owner cleared", mutableState.value.relatedPosts)
        })
        addCloseable(SEARCH_PERSISTENCE_KEY, persistence)
        viewModelScope.launch {
            reconnections.collect {
                retrySearchAfterReconnect(mutableState, requests::retry) { source -> requests.retrySource(source); requests.activeRequestJob }
            }
        }
    }

    private fun clearDraft() {
        suggestionRefresh.cancelAutocomplete()
        applyDraftAction(SearchAction.ClearDraft)
    }

    internal fun startBranch(initial: SearchAction) {
        if (persistence.awaitsOpeningAction) onAction(initial)
    }

    override fun onAction(action: SearchAction) {
        if (action.editsSearch) persistence.keepUserEdit()
        when (action) {
            SearchAction.ClearDraft -> clearDraft()

            is SearchAction.DraftEdit -> applyDraftAction(action)

            is SearchAction.StageDraftEdit -> stageDraftEdit(action.edit)

            is SearchAction.SelectMode -> selectMode(action.mode)

            is SearchAction.ToggleTemporarySource -> changeSources(SearchDraftReducer.toggleTemporarySource(mutableState.value, action.source))
            is SearchAction.SelectTemporarySources -> changeSources(
                SearchDraftReducer.selectSources(mutableState.value, SearchSourceScope.fromSources(action.sources)),
            )

            is SearchAction.SelectSuggestionScope -> selectSuggestionScope(action)

            is SearchAction.AutocompleteChanged -> suggestionRefresh.refreshAutocomplete(action.input)

            is SearchAction.StartTitleSearch -> runAfterRestoration { startTitleSearch(action.input) }

            SearchAction.RefreshAutocomplete -> suggestionRefresh.refreshAutocomplete(mutableState.value.suggestions.input)

            SearchAction.ClearAutocomplete -> clearSuggestionState()

            SearchAction.UndoSearch -> stepHistory(back = true)

            SearchAction.RedoSearch -> stepHistory(back = false)

            SearchAction.ApplyDraft -> if (editsBeforeRestoration.isEmpty()) applyShownDraft() else runAfterRestoration(::applyShownDraft)

            SearchAction.SettleSearch -> if (liveSearch.cancel()) applyDraft() else settlement.settle()

            is SearchAction.ApplyHistoricalQuery -> runAfterRestoration {
                applyHistoricalQuery(action.query, action.sourceScope, action.play)
                action.fromInbox?.let(::rememberInboxOpened)
            }

            is SearchAction.PlayResults -> publishReduction(SearchStateReducer.play(mutableState.value, action))

            SearchAction.CancelPlay -> mutableState.value = mutableState.value.copy(playRequestId = null)

            is SearchAction.ApplyTagSearch -> runAfterRestoration { applyTagSearch(action) }

            is SearchAction.EditSavedSearch -> runAfterRestoration { editSavedSearch(action) }

            SearchAction.EndSavedSearchEdit -> endSavedSearchEdit()

            is SearchAction.RetrySource -> requests.retrySource(action.source)

            SearchAction.Retry -> requests.retry()

            SearchAction.LoadNextPage -> loadNextPage()

            SearchAction.CancelActiveRequest -> requests.cancelActiveRequest()

            SearchAction.Restore -> restore()

            SearchAction.Resume -> resumeRoute()

            is SearchAction.CommitTagInput -> commitTagInput(action.input)

            is SearchAction.RememberResolvedPost -> {
                mutableState.value = mutableState.value.withResolvedPosts(
                    mutableState.value.query.appliedQueryHash, listOf(action.post),
                )
            }

            is SearchAction.OpenRelatedResult -> {
                settlement.settle()
                openRelatedResult(action)
            }

            is SearchAction.ScrollChanged -> persistScroll(action)
            SearchAction.ScrollDragged -> reduce(SearchStateChange.CachedFirstPageScrolled)

            is SearchAction.ScrollRestorationApplied -> reduce(
                SearchStateChange.ScrollRestorationApplied(action.requestId),
            )

            is SearchAction.OpenResult -> {
                settlement.settle()
                publishReduction(SearchStateReducer.reduce(mutableState.value, action))
            }
        }
    }

    private fun selectSuggestionScope(action: SearchAction.SelectSuggestionScope) {
        val reduction = SearchDraftReducer.selectScope(mutableState.value, action.scope)
        if (reduction.accepted) {
            mutableState.value = reduction.state
            suggestionRefresh.refreshAutocomplete(mutableState.value.suggestions.input)
        }
    }

    private fun stepHistory(back: Boolean) {
        endSavedSearchEdit()
        clearSuggestionState()
        val current = mutableState.value
        val onScreen = current.appliedHistoryEntry(persistence.savedScroll ?: SearchScrollState(0, 0))
        val step = (if (back) current.history.stepBack(onScreen) else current.history.stepForward(onScreen)) ?: return
        if (!restoreDraft(step.target.query, step.target.sourceScope)) return
        mutableState.value = mutableState.value.copy(history = step.history)
        requests.runDraft(acceptance = SearchAcceptance.Step(step.target.scrollState))
    }

    private fun applyShownDraft() {
        if (mutableState.value.showsDraft) settlement.settle() else applyDraft()
        clearSuggestionState()
    }

    private fun applyDraftAction(action: SearchAction.DraftEdit) {
        if (!holdUntilRestored(action)) mutateDraft { SearchDraftReducer.edit(it, action) }
    }

    private fun holdUntilRestored(edit: SearchAction.DraftEdit): Boolean {
        val restoration = mutableState.value.restoration
        val waits = restoration == SearchRestorationUiState.NotStarted || restoration == SearchRestorationUiState.Restoring
        if (waits) editsBeforeRestoration += edit
        return waits
    }

    private fun applyHeldEdits(): Boolean {
        val edits = editsBeforeRestoration.toList().also { editsBeforeRestoration.clear() }
        mutableState.value = edits.fold(mutableState.value, SearchDraftReducer::edit)
        return edits.isNotEmpty()
    }

    private fun stageDraftEdit(edit: SearchAction.DraftEdit) {
        if (holdUntilRestored(edit)) {
            draftStaged = true
            return
        }
        liveSearch.cancel()
        mutableState.value = SearchDraftReducer.edit(mutableState.value, edit)
        persistDraftQuery()
        draftStaged = true
    }

    private fun selectMode(mode: QueryMode) {
        suggestionRefresh.cancelAutocomplete()
        val current = SearchDraftReducer.selectMode(mutableState.value, mode).state
        mutableState.value = current
        persistDraftQuery()
        suggestionRefresh.refreshTrending()
        if (current.hasCommittedSearch) scheduleLiveSearch()
    }

    private fun changeSources(reduction: SearchDraftReduction) {
        val input = mutableState.value.suggestions.input
        if (!reduction.accepted) return
        suggestionRefresh.cancelAutocomplete()
        mutableState.value = reduction.state
        persistDraftQuery()
        if (input.isBlank()) suggestionRefresh.refreshTrending()
        suggestionRefresh.refreshAutocomplete(input)
        if (reduction.state.hasCommittedSearch) scheduleLiveSearch()
    }

    private val SearchUiState.runsDraft: Boolean
        get() = execution.request?.takeUnless { it.isPage }?.let { request ->
            execution.submittedQuery == query.draft && request.sourceScope == query.draftSourceScope
        } == true

    private val SearchUiState.showsDraft: Boolean
        get() = suggestions.input.isBlank() && (
            runsDraft ||
                execution.request?.isPage != false && content.hasExecutedSearch && !hasPendingChanges && content.error == null
        )

    private val SearchUiState.hasCommittedSearch: Boolean
        get() = content.hasExecutedSearch || execution.liveSearchWaiting || execution.request?.isPage == false

    private fun applyDraft() {
        val pending = mutableState.value.suggestions.input.trim()
        if (pending.isNotEmpty() && pending.all(Char::isDigit) && SearchDraftReducer.canCommitInput(mutableState.value, pending)) {
            val draftBefore = mutableState.value.query.draft
            commitTagInput(pending)
            if (mutableState.value.query.draft == draftBefore) return
        }
        requests.runDraft(liveKind())
    }

    private fun liveKind() =
        if (mutableState.value.content.hasExecutedSearch) SearchRequestKind.REPLACE else SearchRequestKind.INITIAL

    private fun scheduleLiveSearch() {
        val current = mutableState.value
        val request = current.execution.request
        val runsDraft = current.runsDraft
        val cancelsRequest = request != null && !request.isPage && !runsDraft
        if (cancelsRequest) requests.cancelActiveRequest()
        val supersedesFirstSearch = !current.content.hasExecutedSearch && (cancelsRequest || firstSearchSuperseded)
        if ((current.hasPendingChanges || supersedesFirstSearch) && !runsDraft) {
            firstSearchSuperseded = supersedesFirstSearch
            liveSearch.schedule(singleSource = current.query.draftSourceScope is SearchSourceScope.Single)
        } else {
            firstSearchSuperseded = false
            liveSearch.cancel()
        }
    }

    private fun applyTagSearch(action: SearchAction.ApplyTagSearch) {
        endSavedSearchEdit()
        val reduction = SearchDraftReducer.prepareTagSearch(
            state = mutableState.value,
            includeTermGroups = action.includeTermGroups,
            excludeTerms = action.excludeTerms,
            mode = action.mode,
        )
        if (!reduction.accepted) {
            effectChannel.trySend(SearchEffect.ShowMessage("Search source is unavailable"))
            return
        }
        mutableState.value = reduction.state
        persistDraftQuery()
        requests.runDraft()
    }

    private fun runAfterRestoration(search: () -> Unit) {
        if (mutableState.value.restoration is SearchRestorationUiState.Restored) {
            search()
            return
        }
        pendingRootSearch = search
        restore()
    }

    private fun applyHistoricalQuery(query: Query, sourceScope: SearchSourceScope, play: Boolean = false) {
        endSavedSearchEdit()
        if (!restoreDraft(query, sourceScope)) return
        requests.runDraft()
        if (play) mutableState.value = mutableState.value.let { it.copy(playRequestId = it.execution.activeRequestId) }
    }

    private fun rememberInboxOpened(savedSearchId: String) {
        val opened = mutableState.value.inboxOpenedSearches + savedSearchId
        persistence.inboxOpenedSearches = opened
        mutableState.value = mutableState.value.copy(inboxOpenedSearches = opened)
    }

    private fun startTitleSearch(input: String) {
        liveSearch.cancel()
        draftStaged = false
        firstSearchSuperseded = false
        endSavedSearchEdit()
        if (!restoreDraft(emptySearchQuery(), SearchSourceScope.GlobalUnified)) return
        suggestionRefresh.refreshAutocomplete(input)
        effectChannel.trySend(SearchEffect.OpenComposer)
    }

    private fun editSavedSearch(action: SearchAction.EditSavedSearch) {
        endSavedSearchEdit()
        val scope = action.sourceScope
        if (scope is SearchSourceScope.Temporary && scope.reconciledWith(mutableState.value.query.availableSources.toSet()) != scope) {
            effectChannel.trySend(SearchEffect.ShowMessage("Multi-Search sources are unavailable"))
            return
        }
        if (!restoreDraft(action.query, scope, editingSavedSearchId = action.id)) return
        effectChannel.trySend(SearchEffect.OpenComposer)
        requests.runDraft()
    }

    private fun endSavedSearchEdit() {
        persistence.editingSavedSearchId = null
        val current = mutableState.value
        if (current.editingSavedSearchId != null) mutableState.value = current.copy(editingSavedSearchId = null)
    }

    private fun restoreDraft(query: Query, sourceScope: SearchSourceScope, editingSavedSearchId: String? = null): Boolean {
        val reduction = SearchDraftReducer.restoreDraft(mutableState.value, query)
        if (!reduction.accepted) {
            effectChannel.trySend(SearchEffect.ShowMessage("Search source is unavailable"))
            return false
        }
        val restoredScope = sourceScope.reconciledWith(mutableState.value.query.availableSources.toSet())
        if (sourceScope is SearchSourceScope.Temporary && restoredScope !is SearchSourceScope.Temporary) {
            effectChannel.trySend(SearchEffect.ShowMessage("Multi-Search sources are unavailable"))
            return false
        }
        suggestionRefresh.cancelAutocomplete()
        mutableState.value = reduction.state.copy(
            query = reduction.state.query.copy(draftSourceScope = restoredScope),
            editingSavedSearchId = editingSavedSearchId,
        )
        persistence.editingSavedSearchId = editingSavedSearchId
        persistDraftQuery()
        return true
    }

    override fun loadNextPage() {
        val current = mutableState.value
        if (current.content.canLoadMore && current.execution.continuation != null) requests.launchPage()
    }

    override fun retryPage() = onAction(SearchAction.Retry)

    override fun rememberResolvedPost(post: Post) = onAction(SearchAction.RememberResolvedPost(post))

    private fun openRelatedResult(action: SearchAction.OpenRelatedResult) {
        if (action.index !in action.visibleResults.indices) return
        val request = mutableState.value.relatedPosts.requestOrNull ?: return
        onAction(SearchAction.CancelPlay)
        effectChannel.trySend(
            SearchEffect.OpenViewer(
                posts = action.visibleResults.toList(),
                context = relatedViewerContext(request.seed, action.index),
                liveSearchBinding = false,
            )
        )
        mutableState.value.restoration.openScrollRequestId?.let { requestId ->
            reduce(SearchStateChange.ScrollRestorationApplied(requestId))
        }
    }

    fun synchronizeEnvironment(settings: AppSettings) {
        val previous = latestEnvironmentSettings
        latestEnvironmentSettings = settings
        if (previous != null && previous.activeProfileId != settings.activeProfileId) {
            clearSuggestionState()
        }
        if (runtime == null) return
        val selectedSources = mutableState.value.query.draftSources
        val weightsChanged = previous != null && selectedSources.size > 1 &&
            com.theoriacodex.data.repository.SourceWeightSettings.weightsFor(previous.runtime, selectedSources) !=
            com.theoriacodex.data.repository.SourceWeightSettings.weightsFor(settings.runtime, selectedSources)
        reconcileEnvironment(settings, scheduleRetry = !weightsChanged)
        if (weightsChanged) scheduleMixedSearch()
    }

    private fun scheduleMixedSearch() {
        val current = mutableState.value
        if (!current.hasCommittedSearch) return
        if (current.execution.request?.isPage == false) requests.cancelActiveRequest()
        liveSearch.schedule(singleSource = false)
    }

    private fun reconcileEnvironment(settings: AppSettings, scheduleRetry: Boolean): Boolean {
        val hadExecutedSearch = mutableState.value.content.hasExecutedSearch
        val settingsChanged = runtime != settings.runtime
        runtime = settings.runtime
        val current = mutableState.value
        val availableSources = coordinator.availableSources
        val available = availableSources.toSet()
        val sourcesChanged = available != current.query.availableSources.toSet()
        val next = SearchDraftReducer.reconcileEnvironment(
            current,
            availableSources = availableSources,
            enabledSources = settings.runtime.enabledSources,
            sourceTermLimits = coordinator.sourceTermLimits(),
            scopesBySource = coordinator.searchScopesBySource(),
            exactTagSources = coordinator.exactTagSources(),
        )
        mutableState.value = next
        val draftChanged = next.query.draft != current.query.draft
        val appliedChanged = next.query.applied != current.query.applied
        persistDraftQuery()
        val requiresRetry = hadExecutedSearch && (settingsChanged || sourcesChanged || draftChanged || appliedChanged)
        if (requiresRetry && scheduleRetry) {
            requests.rerunApplied(
                relatedResetReason = "environment: runtime=$settingsChanged sources=$sourcesChanged " +
                    "draft=$draftChanged applied=$appliedChanged",
            )
        }
        return requiresRetry
    }

    private fun mutateDraft(mutation: (SearchUiState) -> SearchUiState) {
        mutableState.value = mutation(mutableState.value)
        persistDraftQuery()
        scheduleLiveSearch()
    }

    private fun commitTagInput(input: String) {
        val reduction = SearchDraftReducer.commitInput(mutableState.value, input)
        if (!reduction.accepted) {
            mutableState.value = reduction.state
            updateSuggestionInput(input)
            return
        }
        val directGalleryId = SearchDraftReducer.directNhentaiGalleryIdCandidate(reduction.state.query.draft)
            ?.takeIf { input.trim().all(Char::isDigit) }
        if (directGalleryId != null) {
            clearSuggestionState()
            viewModelScope.launch { openDirectNhentaiGallery(directGalleryId) }
            return
        }
        mutableState.value = reduction.state
        clearSuggestionState()
        persistDraftQuery()
        scheduleLiveSearch()
    }

    private suspend fun openDirectNhentaiGallery(galleryId: String) {
        effectChannel.send(coordinator.directNhentaiGalleryEffect(galleryId, mutableState.value.content.results))
    }

    private fun restore() {
        if (restoring.isBusy) return
        if (mutableState.value.restoration is SearchRestorationUiState.Restored) return
        reduce(SearchStateChange.BeginRestoration)
        restoring.launchIfIdle {
            runCatchingPreservingCancellation {
                val savedDraft = persistence.savedDraft
                val initialization = persistence.initialize()
                runtime = initialization.runtime
                val appliedHash = searchExecutionKey(
                    initialization.query,
                    initialization.sourceScope,
                )
                mutableState.value = SearchStateReducer.restore(initialization, appliedHash)
                    .copy(inboxOpenedSearches = persistence.inboxOpenedSearches)
                val environmentChanged = latestEnvironmentSettings?.let { settings ->
                    reconcileEnvironment(settings, scheduleRetry = false)
                } == true
                restoreSavedDraft(savedDraft)
                val scroll = persistence.restoredScroll(mutableState.value.query)
                val edited = applyHeldEdits()
                reduce(SearchStateChange.RestorationCompleted(scrollState = scroll))
                persistDraftQuery()
                suggestionRefresh.refreshTrending()
                val pendingSearch = pendingRootSearch.also { pendingRootSearch = null }
                if (pendingSearch != null) {
                    pendingSearch()
                } else if (environmentChanged) {
                    requests.rerunApplied()
                } else {
                    requests.resumeSearchIfNeeded(keepsDraft = true)
                }
                if (edited && pendingSearch == null && !draftStaged) scheduleLiveSearch()
            }.onFailure {
                reduce(SearchStateChange.RestorationFailed)
            }
        }
    }

    private fun restoreSavedDraft(saved: SavedSearchDraft?) {
        if (saved == null) return
        val reduction = SearchDraftReducer.restoreDraft(mutableState.value, saved.query)
        val query = reduction.state.query
        val scope = saved.sourceScope ?: query.draftSourceScope
        if (!reduction.accepted || !query.availableSources.containsAll(scope.explicitSources)) return endSavedSearchEdit()
        mutableState.value = reduction.state.copy(
            query = query.copy(draftSourceScope = scope), editingSavedSearchId = persistence.editingSavedSearchId,
        )
    }

    private fun persistScroll(action: SearchAction.ScrollChanged) {
        if (action.firstVisibleItemIndex > 0 && mutableState.value.execution.request?.cachedFirstPage == CachedFirstPage.SHOWN) {
            reduce(SearchStateChange.CachedFirstPageScrolled)
        }
        if (!mutableState.value.restoration.allowsScrollPersistence) return
        val scroll = SearchScrollState(action.firstVisibleItemIndex.coerceAtLeast(0), action.firstVisibleItemOffsetPx.coerceAtLeast(0))
        persistence.saveViewedScroll(mutableState.value.query, scroll)
        if ((scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemOffsetPx > 0) && !mutableState.value.loading) settlement.settle()
    }

    private fun resumeRoute() {
        requestRouteEntryScrollRestoration()
        if (draftStaged) {
            draftStaged = false
            runAfterRestoration(::scheduleLiveSearch)
        }
        requests.resumeSearchIfNeeded()
    }

    private fun requestRouteEntryScrollRestoration() {
        if (mutableState.value.restoration !is SearchRestorationUiState.Restored) return
        val scrollState = persistence.savedScroll ?: return
        reduce(SearchStateChange.RouteEntryScrollRestorationRequested(scrollState, keepLiveGrid = true))
    }

    private fun persistDraftQuery() = persistence.saveDraft(mutableState.value.query)
    private fun updateSuggestionInput(input: String) {
        mutableState.value = mutableState.value.withSuggestionInput(input)
    }
    private fun sourcesFor(scope: SearchSourceScope): SearchSources = SearchSources.of(
        runtime ?: SourceRuntimeSettings(), scope, coordinator.availableSources.toSet(),
    )

    private fun clearSuggestionState() {
        suggestionRefresh.cancelAutocomplete()
        val current = mutableState.value
        mutableState.value = current.copy(suggestions = SearchSuggestionsUiState())
    }

    private fun reduce(change: SearchStateChange) {
        mutableState.value = SearchStateReducer.reduce(mutableState.value, change).state
    }

    private fun publishReduction(reduction: com.theoriacodex.app.search.state.SearchReduction) {
        mutableState.value = reduction.state
        reduction.effects.forEach(::publishEffect)
    }

    private fun publishEffect(effect: SearchEffect) {
        when (effect) {
            is SearchEffect.OpenViewer -> viewModelScope.launch {
                persistence.saveViewerContext(effect.context)
                effectChannel.send(effect)
            }

            is SearchEffect.ShowMessage,
            SearchEffect.OpenComposer,
            -> effectChannel.trySend(effect)
        }
    }

    override fun onCleared() {
        effectChannel.close()
    }

    private companion object {
        const val DEFAULT_AUTOCOMPLETE_DELAY_MS = 300L
        const val DEFAULT_ROOT_REQUEST_TIMEOUT_MS = 60_000L
        const val SEARCH_PERSISTENCE_KEY = "search-persistence"
    }
}

private val SearchAction.editsSearch: Boolean
    get() = when (this) {
        is SearchAction.DraftEdit,
        is SearchAction.StageDraftEdit,
        is SearchAction.SelectMode,
        is SearchAction.ToggleTemporarySource,
        is SearchAction.SelectTemporarySources,
        is SearchAction.CommitTagInput,
        is SearchAction.ApplyTagSearch,
        -> true

        else -> false
    }
