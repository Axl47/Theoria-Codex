package com.theoriacodex.app.search

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.flow.emptyFlow
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.search.state.appliedHistoryEntry
import com.theoriacodex.app.search.state.CachedFirstPage
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchDraftReducer
import com.theoriacodex.app.search.state.SearchDraftReduction
import com.theoriacodex.app.search.state.SearchEffect
import com.theoriacodex.app.search.state.SearchRequest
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
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.related.retainedLikedPostIds
import com.theoriacodex.app.related.relatedViewerContext
import com.theoriacodex.app.related.requestOrNull
import com.theoriacodex.app.ui.state.RouteStateOwner
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.SourceRuntimeSettings
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingUnlessCallerCancelled
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

@Suppress("LargeClass")
class SearchViewModel(
    private val coordinator: SearchCoordinator,
    savedStateHandle: SavedStateHandle,
    private val executionService: SearchExecutionService = coordinator,
    private val relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
    private val suggestionDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val autocompleteDelayMs: Long = DEFAULT_AUTOCOMPLETE_DELAY_MS,
    private val rootRequestTimeoutMs: Long = DEFAULT_ROOT_REQUEST_TIMEOUT_MS,
    scrollPersistenceDelayMs: Long = DEFAULT_SCROLL_PERSISTENCE_DELAY_MS,
    scrollPersistenceDispatcher: CoroutineDispatcher = Dispatchers.IO,
    reconnections: Flow<Unit> = emptyFlow(),
    liveSearchDelays: LiveSearchDelays = LiveSearchDelays(),
    relatedPostsLog: (String) -> Unit = {},
    private val homeSearch: Boolean = true,
) : ViewModel(), RouteStateOwner<SearchUiState, SearchAction, SearchEffect>, ViewerFeedOwner {
    private val mutableState = MutableStateFlow(initialSearchState(coordinator.availableSources))
    private val effectChannel = Channel<SearchEffect>(capacity = Channel.BUFFERED)
    private val relatedDiagnostics = com.theoriacodex.app.related.RelatedPostsDiagnostics("Search", this, relatedPostsLog)
    private val relatedPosts = RelatedPostsRouteController(
        scope = viewModelScope,
        loader = relatedPostsLoader,
        currentState = { mutableState.value.relatedPosts },
        canonicalPosts = { mutableState.value.content.results },
        promotePost = { post, insertionIndex ->
            val current = mutableState.value
            mutableState.value = current.copy(
                content = current.content.copy(
                    results = com.theoriacodex.app.related.promoteRelatedPost(
                        current.content.results,
                        post,
                        insertionIndex,
                    ),
                    displayVersion = current.content.displayVersion + 1,
                ),
            )
        },
        updateState = { related ->
            relatedDiagnostics.record("state updated", related)
            mutableState.value = mutableState.value.copy(relatedPosts = related)
        },
        onClear = { state, reason -> relatedDiagnostics.record("clear: $reason", state) },
    )

    override val state: StateFlow<SearchUiState> = mutableState.asStateFlow()
    override val effects: Flow<SearchEffect> = effectChannel.receiveAsFlow()
    override val streamSource = ViewerStreamSource.SEARCH
    override val viewerFeed: ViewerFeedSnapshot get() = mutableState.value.viewerFeed()
    override val viewerFeedChanges: Flow<ViewerFeedSnapshot> = mutableState.map { it.viewerFeed() }.distinctUntilChanged()
    override val related: RelatedPostsRouteController get() = relatedPosts

    private var nextRequestId = 0L
    private var activeRequestJob: Job? = null
    private val restoring = SoleJob(viewModelScope)
    private var pendingRootSearch: (() -> Unit)? = null
    private var draftStaged = false
    private var firstSearchSuperseded = false
    private var latestEnvironmentSettings: AppSettings? = null
    private var runtime: SourceRuntimeSettings? = null
    private val suggestionRefresh =
        SearchSuggestionRefresher(
            viewModelScope, mutableState, coordinator, suggestionDispatcher, autocompleteDelayMs,
            activeProfileId = { latestEnvironmentSettings?.activeProfileId },
        )
    private val scrollPersistence = coordinator.scrollPersistence(scrollPersistenceDispatcher, scrollPersistenceDelayMs)
    private val session = SearchSessionStore(savedStateHandle)
    private val liveSearch = LiveSearchScheduler(
        viewModelScope, liveSearchDelays,
        onWaitingChanged = { waiting ->
            val current = mutableState.value
            mutableState.value = current.copy(execution = current.execution.copy(liveSearchWaiting = waiting))
        },
    ) { runDraft(liveKind(), SearchAcceptance.Live) }
    private val settlement = SearchSettlement(mutableState, viewModelScope) { executionService.recordAcceptedSearch(it) }
    init {
        relatedDiagnostics.record("owner created", mutableState.value.relatedPosts)
        addCloseable("related-posts-diagnostics", java.io.Closeable {
            relatedDiagnostics.record("owner cleared", mutableState.value.relatedPosts)
        })
        addCloseable(SEARCH_SCROLL_PERSISTENCE_KEY, scrollPersistence)
        viewModelScope.launch {
            reconnections.collect {
                retrySearchAfterReconnect(mutableState, ::retry) { source -> retrySource(source); activeRequestJob }
            }
        }
    }

    private fun clearDraft() {
        suggestionRefresh.cancelAutocomplete()
        applyDraftAction(SearchAction.ClearDraft)
    }

    internal fun startBranch(initial: SearchAction) {
        if (!session.hasBranchQuery) onAction(initial)
    }

    override fun onAction(action: SearchAction) {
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

            SearchAction.ApplyDraft -> {
                if (mutableState.value.showsDraft) settlement.settle() else applyDraft()
                clearSuggestionState()
            }

            SearchAction.SettleSearch -> if (liveSearch.cancel()) applyDraft() else settlement.settle()

            is SearchAction.ApplyHistoricalQuery -> runAfterRestoration {
                applyHistoricalQuery(action.query, action.sourceScope, action.play)
            }

            is SearchAction.PlayResults -> publishReduction(SearchStateReducer.play(mutableState.value, action))

            SearchAction.CancelPlay -> mutableState.value = mutableState.value.copy(playRequestId = null)

            is SearchAction.ApplyTagSearch -> runAfterRestoration { applyTagSearch(action) }

            is SearchAction.EditSavedSearch -> runAfterRestoration { editSavedSearch(action) }

            SearchAction.EndSavedSearchEdit -> endSavedSearchEdit()

            is SearchAction.RetrySource -> retrySource(action.source)

            SearchAction.Retry -> retry()

            SearchAction.LoadNextPage -> loadNextPage()

            SearchAction.CancelActiveRequest -> cancelActiveRequest()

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
        val onScreen = current.appliedHistoryEntry(session.savedScroll ?: SearchScrollState(0, 0))
        val step = (if (back) current.history.stepBack(onScreen) else current.history.stepForward(onScreen)) ?: return
        if (!restoreDraft(step.target.query, step.target.sourceScope)) return
        mutableState.value = mutableState.value.copy(history = step.history)
        runDraft(acceptance = SearchAcceptance.Step(step.target.scrollState))
    }

    private fun applyDraftAction(action: SearchAction.DraftEdit) {
        mutateDraft { SearchDraftReducer.edit(it, action) }
    }

    private fun stageDraftEdit(edit: SearchAction.DraftEdit) {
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
        runDraft(liveKind())
    }

    private fun liveKind() =
        if (mutableState.value.content.hasExecutedSearch) SearchRequestKind.REPLACE else SearchRequestKind.INITIAL

    private fun scheduleLiveSearch() {
        val current = mutableState.value
        val request = current.execution.request
        val runsDraft = current.runsDraft
        val cancelsRequest = request != null && !request.isPage && !runsDraft
        if (cancelsRequest) cancelActiveRequest()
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
        runDraft()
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
        runDraft()
        if (play) mutableState.value = mutableState.value.let { it.copy(playRequestId = it.execution.activeRequestId) }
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
        runDraft()
    }

    private fun endSavedSearchEdit() {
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
        persistDraftQuery()
        return true
    }

    override fun loadNextPage() {
        val current = mutableState.value
        if (current.content.canLoadMore && current.execution.continuation != null) launchPage()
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
        if (current.execution.request?.isPage == false) cancelActiveRequest()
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
            rerunApplied(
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

    private fun resumeSearchIfNeeded() {
        val current = mutableState.value
        if (
            current.execution.activeRequestId != null ||
            !current.content.hasExecutedSearch ||
            current.hasPendingChanges ||
            current.content.results.isNotEmpty()
        ) {
            return
        }
        rerunApplied(paintCachedFirstPage = true)
    }

    private fun runDraft(
        kind: SearchRequestKind = SearchRequestKind.REPLACE,
        acceptance: SearchAcceptance = SearchAcceptance.Settled,
    ) {
        val query = mutableState.value.query
        launchRootSearch(kind, query.draft, query.draftSourceScope, acceptance)
    }

    private fun rerunApplied(
        relatedResetReason: String = "root search (${SearchRequestKind.RETRY})",
        paintCachedFirstPage: Boolean = false,
    ) {
        val query = mutableState.value.query
        launchRootSearch(
            SearchRequestKind.RETRY, query.applied, query.appliedSourceScope,
            acceptance = null, relatedResetReason, paintCachedFirstPage,
        )
    }

    private fun launchRootSearch(
        kind: SearchRequestKind,
        query: Query,
        sourceScope: SearchSourceScope,
        acceptance: SearchAcceptance?,
        relatedResetReason: String = "root search ($kind)",
        paintCachedFirstPage: Boolean = false,
    ) {
        relatedPosts.clear(relatedResetReason)
        liveSearch.cancel()
        firstSearchSuperseded = false
        cancelActiveRequest()
        val executionKey = searchExecutionKey(query, sourceScope)
        acceptance?.let {
            settlement.begin(settle = it == SearchAcceptance.Settled, steppedTo = executionKey.takeIf { _ -> it is SearchAcceptance.Step })
        }
        val request = SearchRequest(++nextRequestId, kind, query, sourceScope, executionKey)
        reduce(SearchStateChange.BeginRequest(request))
        launchRequest(request, failureMessage = "Search failed", timeoutMessage = ROOT_REQUEST_TIMEOUT_MESSAGE) {
            if (paintCachedFirstPage) {
                val posts = executionService.cachedFirstPage(request.executionKey, sourcesFor(request.sourceScope).enabled)
                reduce(SearchStateChange.ShowCachedFirstPage(request.id, posts))
            }
            executeRootRequest(request, acceptance)
        }
    }

    private fun launchRequest(
        request: SearchRequest,
        failureMessage: String,
        timeoutMessage: String = failureMessage,
        block: suspend CoroutineScope.() -> Unit,
    ) {
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                runCatchingUnlessCallerCancelled { block() }.onFailure { error ->
                    val message = if (error is TimeoutCancellationException) timeoutMessage else error.message ?: failureMessage
                    reduce(SearchStateChange.RequestFailed(request.id, message))
                }
            } finally {
                if (!isActive) reduce(SearchStateChange.RequestCancelled(request.id))
            }
        }
        activeRequestJob = job
        job.invokeOnCompletion { if (activeRequestJob === job) activeRequestJob = null }
        job.start()
    }

    private suspend fun executeRootRequest(request: SearchRequest, acceptance: SearchAcceptance?) =
        withTimeout(rootRequestTimeoutMs) {
            val publisher = RootResultPublisher(request, acceptance)
            val sources = sourcesFor(request.sourceScope)
            val result = executionService.executeInitial(request.query, request.sourceScope, sources) { partial ->
                if (mutableState.value.showsPartialResults(request.id, partial) &&
                    publisher.publish(partial, SearchStateChange.PartialResult(request.id, partial)) && acceptance != null
                ) {
                    settlement.partial(partial)
                }
            }
            coroutineContext.ensureActive()
            if (!mutableState.value.admits(request.id, result.executionKey)) {
                reduce(SearchStateChange.RequestCancelled(request.id))
                return@withTimeout
            }
            if (!publisher.publish(result, SearchStateChange.RootResult(request.id, result))) return@withTimeout
            rememberFirstPage(result)
            persistDraftQuery()
            if (acceptance != null) settlement.answered(result)
        }

    private inner class RootResultPublisher(
        private val request: SearchRequest,
        acceptance: SearchAcceptance?,
    ) {
        private var pendingAcceptance = acceptance

        suspend fun publish(result: SearchExecutionResult, change: SearchStateChange): Boolean {
            val acceptance = pendingAcceptance
            if (homeSearch && acceptance != null) scrollPersistence.reset(result.executionKey) {
                executionService.persistAppliedSearch(result.query, result.sourceScope, result.executionKey)
            }
            if (!mutableState.value.admits(request.id, result.executionKey)) return false
            val previous = mutableState.value
            reduce(change)
            pendingAcceptance = null
            if (acceptance != null) showAcceptedSearch(previous, acceptance)
            return true
        }
    }

    private fun rememberFirstPage(result: SearchExecutionResult) {
        if (result is SearchExecutionResult.Success && result.posts.isNotEmpty()) {
            viewModelScope.launch { executionService.rememberFirstPage(result.executionKey, result.posts) }
        }
    }

    private fun showAcceptedSearch(previous: SearchUiState, acceptance: SearchAcceptance) {
        if (!homeSearch) session.saveBranch(mutableState.value.query)
        settlement.shown(previous, session.savedScroll ?: SearchScrollState(0, 0))
        val restoredPlace = (acceptance as? SearchAcceptance.Step)?.scrollState
        val scrollState = restoredPlace ?: SearchScrollState(0, 0)
        session.saveScroll(scrollState)
        reduce(
            if (restoredPlace != null) SearchStateChange.RouteEntryScrollRestorationRequested(scrollState)
            else SearchStateChange.ScrollResetRequested,
        )
    }

    private fun retry() {
        val current = mutableState.value
        if (current.content.error?.requestKind == SearchRequestKind.PAGE) {
            launchPage(current.execution.pageRetrySource)
        } else {
            rerunApplied()
        }
    }

    private fun retrySource(source: SourceKey) {
        val current = mutableState.value
        if (current.execution.activeRequestId != null || current.content.statuses.none {
            it.source == source && it.state == com.theoriacodex.domain.orchestration.SourceRunState.FAILED
        }) return
        launchPage(source)
    }

    private fun launchPage(retrySource: SourceKey? = null) {
        val current = mutableState.value
        val continuation = current.execution.continuation
        cancelActiveRequest()
        val request = SearchRequest(
            id = ++nextRequestId,
            kind = SearchRequestKind.PAGE,
            query = continuation?.query ?: current.query.applied,
            sourceScope = current.query.appliedSourceScope,
            executionKey = continuation?.executionKey ?: current.query.appliedQueryHash,
        )
        reduce(SearchStateChange.BeginRequest(request, retrySource))
        launchRequest(request, failureMessage = "Could not load more results") {
            val result = if (retrySource == null) executionService.executePage(requireNotNull(continuation))
            else executionService.retrySource(
                request.query, request.sourceScope, sourcesFor(request.sourceScope), continuation, retrySource,
            )
            coroutineContext.ensureActive()
            reduce(SearchStateChange.PageResult(request.id, result))
        }
    }

    private fun cancelActiveRequest() {
        val requestId = mutableState.value.execution.activeRequestId
        if (requestId != null) settlement.superseded()
        activeRequestJob?.cancel(CancellationException("Search route request cancelled"))
        activeRequestJob = null
        requestId?.let { reduce(SearchStateChange.RequestCancelled(it)) }
    }

    private fun restore() {
        if (restoring.isBusy) return
        if (mutableState.value.restoration is SearchRestorationUiState.Restored) return
        reduce(SearchStateChange.BeginRestoration)
        restoring.launchIfIdle {
            runCatchingPreservingCancellation {
                val defaults = coordinator.initializeRoute(restorePrevious = homeSearch)
                val initialization = if (homeSearch) defaults else session.restoreBranch(defaults)
                runtime = initialization.runtime
                val appliedHash = searchExecutionKey(
                    initialization.query,
                    initialization.sourceScope,
                )
                mutableState.value = SearchStateReducer.restore(initialization, appliedHash)
                val environmentChanged = latestEnvironmentSettings?.let { settings ->
                    reconcileEnvironment(settings, scheduleRetry = false)
                } == true
                val restoredQuery = restoreSavedDraft()
                val applied = mutableState.value.query
                val scroll = session.savedScroll ?: if (!homeSearch) null else coordinator.restoreSearchScrollState(
                    queryHash = applied.appliedQueryHash,
                    sourceScope = applied.appliedSourceScope,
                )
                reduce(
                    SearchStateChange.RestorationCompleted(
                        restoredQuery = restoredQuery,
                        scrollState = scroll,
                    ),
                )
                persistDraftQuery()
                suggestionRefresh.refreshTrending()
                val pendingSearch = pendingRootSearch.also { pendingRootSearch = null }
                if (pendingSearch != null) {
                    pendingSearch()
                } else if (environmentChanged) {
                    rerunApplied()
                } else {
                    resumeSearchIfNeeded()
                }
            }.onFailure { error ->
                reduce(
                    SearchStateChange.RestorationFailed(
                        error.message ?: "Could not restore Search",
                    ),
                )
            }
        }
    }

    private fun restoreSavedDraft(): Boolean {
        val savedQuery = session.savedDraft() ?: return false
        if (!homeSearch && savedQuery == mutableState.value.query.applied) return false
        val reduction = SearchDraftReducer.restoreDraft(mutableState.value, savedQuery)
        if (reduction.accepted) mutableState.value = reduction.state
        return reduction.accepted
    }

    private fun persistScroll(action: SearchAction.ScrollChanged) {
        if (action.firstVisibleItemIndex > 0 && mutableState.value.execution.request?.cachedFirstPage == CachedFirstPage.SHOWN) {
            reduce(SearchStateChange.CachedFirstPageScrolled)
        }
        if (!mutableState.value.restoration.allowsScrollPersistence) return
        val scroll = SearchScrollState(action.firstVisibleItemIndex.coerceAtLeast(0), action.firstVisibleItemOffsetPx.coerceAtLeast(0))
        session.saveScroll(scroll)
        if ((scroll.firstVisibleItemIndex > 0 || scroll.firstVisibleItemOffsetPx > 0) && !mutableState.value.loading) settlement.settle()
        val query = mutableState.value.query
        if (!homeSearch || query.appliedSourceScope is SearchSourceScope.Temporary) return
        val queryHash = query.appliedQueryHash.takeIf(String::isNotBlank) ?: return
        scrollPersistence.submit(SearchScrollPersistenceTarget(queryHash = queryHash, state = scroll))
    }

    private fun resumeRoute() {
        requestRouteEntryScrollRestoration()
        if (draftStaged) {
            draftStaged = false
            runAfterRestoration(::scheduleLiveSearch)
        }
        resumeSearchIfNeeded()
    }

    private fun requestRouteEntryScrollRestoration() {
        if (mutableState.value.restoration !is SearchRestorationUiState.Restored) return
        val scrollState = session.savedScroll ?: return
        reduce(SearchStateChange.RouteEntryScrollRestorationRequested(scrollState, keepLiveGrid = true))
    }

    private fun persistDraftQuery() = session.saveDraft(mutableState.value.query)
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
                if (homeSearch && effect.context.streamSource != ViewerStreamSource.RELATED) {
                    coordinator.setViewerLaunchContext(effect.context)
                }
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

    private sealed interface SearchAcceptance {
        data object Live : SearchAcceptance

        data object Settled : SearchAcceptance

        data class Step(val scrollState: SearchScrollState) : SearchAcceptance
    }

    private companion object {
        const val DEFAULT_AUTOCOMPLETE_DELAY_MS = 300L
        const val DEFAULT_ROOT_REQUEST_TIMEOUT_MS = 60_000L
        const val DEFAULT_SCROLL_PERSISTENCE_DELAY_MS = 150L
        const val SEARCH_SCROLL_PERSISTENCE_KEY = "search-scroll-persistence"
        const val ROOT_REQUEST_TIMEOUT_MESSAGE = "Search timed out. Check your connection and try again."
    }
}

private fun SearchUiState.viewerFeed() = ViewerFeedSnapshot(
    queryHash = query.appliedQueryHash.takeIf(String::isNotBlank),
    results = content.results,
    canLoadMore = content.canLoadMore,
    loadingMore = loadingMore,
    pageFailed = !loadingMore && content.error?.requestKind == SearchRequestKind.PAGE,
    retainedLikedPostIds = relatedPosts.retainedLikedPostIds,
    relatedPosts = relatedPosts,
)
