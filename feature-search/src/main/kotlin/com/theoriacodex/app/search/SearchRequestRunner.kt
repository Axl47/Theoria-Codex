package com.theoriacodex.app.search

import com.theoriacodex.app.feed.CachedFirstPage
import com.theoriacodex.app.search.state.SearchRequest
import com.theoriacodex.app.search.state.SearchRequestKind
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.search.state.SearchStateChange
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.coroutines.runCatchingUnlessCallerCancelled
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.foldedByFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

internal sealed interface SearchAcceptance {
    data object Live : SearchAcceptance

    data object Settled : SearchAcceptance

    data class Step(val scrollState: SearchScrollState) : SearchAcceptance
}

internal class SearchRequestRunner(
    private val scope: CoroutineScope,
    private val state: StateFlow<SearchUiState>,
    private val executionService: SearchExecutionService,
    private val persistence: SearchPersistence,
    private val settlement: SearchSettlement,
    private val rootRequestTimeoutMs: Long,
    private val sourcesFor: (SearchSourceScope) -> SearchSources,
    private val reduce: (SearchStateChange) -> Unit,
    private val beforeRootSearch: (relatedResetReason: String) -> Unit,
) {
    private var nextRequestId = 0L
    var activeRequestJob: Job? = null
        private set

    fun runDraft(
        kind: SearchRequestKind = SearchRequestKind.REPLACE,
        acceptance: SearchAcceptance = SearchAcceptance.Settled,
    ) {
        val query = state.value.query
        launchRootSearch(kind, query.draft, query.draftSourceScope, acceptance)
    }

    fun rerunApplied(
        relatedResetReason: String = "root search (${SearchRequestKind.RETRY})",
        paintCachedFirstPage: Boolean = false,
    ) {
        val query = state.value.query
        launchRootSearch(
            SearchRequestKind.RETRY, query.applied, query.appliedSourceScope,
            acceptance = null, relatedResetReason, paintCachedFirstPage,
        )
    }

    fun resumeSearchIfNeeded(keepsDraft: Boolean = false) {
        val current = state.value
        if (
            current.execution.activeRequestId != null ||
            !current.content.hasExecutedSearch ||
            (current.draftEdited && !keepsDraft) ||
            current.content.holdsPages
        ) {
            return
        }
        rerunApplied(paintCachedFirstPage = true)
    }

    private fun launchRootSearch(
        kind: SearchRequestKind,
        query: Query,
        sourceScope: SearchSourceScope,
        acceptance: SearchAcceptance?,
        relatedResetReason: String = "root search ($kind)",
        paintCachedFirstPage: Boolean = false,
    ) {
        beforeRootSearch(relatedResetReason)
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
        val job = scope.launch(start = CoroutineStart.LAZY) {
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
                if (state.value.showsPartialResults(request.id, partial) &&
                    publisher.publish(partial, SearchStateChange.PartialResult(request.id, partial)) && acceptance != null
                ) {
                    settlement.partial(partial)
                }
            }
            coroutineContext.ensureActive()
            if (!state.value.admits(request.id, result.executionKey)) {
                reduce(SearchStateChange.RequestCancelled(request.id))
                return@withTimeout
            }
            if (!publisher.publish(result, SearchStateChange.RootResult(request.id, result))) return@withTimeout
            rememberFirstPage(result)
            persistence.saveDraft(state.value.query)
            if (acceptance != null) settlement.answered(result)
        }

    private inner class RootResultPublisher(
        private val request: SearchRequest,
        acceptance: SearchAcceptance?,
    ) {
        private var pendingAcceptance = acceptance

        suspend fun publish(result: SearchExecutionResult, change: SearchStateChange): Boolean {
            val acceptance = pendingAcceptance
            if (acceptance != null) persistence.saveAppliedSearch(result)
            if (!state.value.admits(request.id, result.executionKey)) return false
            val previous = state.value
            reduce(change)
            pendingAcceptance = null
            if (acceptance != null) showAcceptedSearch(previous, acceptance)
            return true
        }
    }

    private fun rememberFirstPage(result: SearchExecutionResult) {
        if (result is SearchExecutionResult.Success && result.posts.isNotEmpty()) {
            scope.launch { executionService.rememberFirstPage(result.executionKey, result.posts.foldedByFile().run { posts + folded }) }
        }
    }

    private fun showAcceptedSearch(previous: SearchUiState, acceptance: SearchAcceptance) {
        persistence.saveAcceptedSearch(state.value.query)
        settlement.shown(previous, persistence.savedScroll ?: SearchScrollState(0, 0))
        val restoredPlace = (acceptance as? SearchAcceptance.Step)?.scrollState
        val scrollState = restoredPlace ?: SearchScrollState(0, 0)
        persistence.saveScroll(scrollState)
        reduce(
            if (restoredPlace != null) SearchStateChange.RouteEntryScrollRestorationRequested(scrollState)
            else SearchStateChange.ScrollResetRequested,
        )
    }

    fun retry() {
        val current = state.value
        if (current.content.error?.requestKind == SearchRequestKind.PAGE) {
            launchPage(current.execution.pageRetrySource)
        } else {
            rerunApplied()
        }
    }

    fun retrySource(source: SourceKey) {
        val current = state.value
        if (current.execution.activeRequestId != null || current.content.statuses.none {
            it.source == source && it.state == com.theoriacodex.domain.orchestration.SourceRunState.FAILED
        }) return
        launchPage(source)
    }

    fun launchPage(retrySource: SourceKey? = null) {
        val current = state.value
        if (current.loading) return
        val continuation = current.content.continuation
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
            val result = if (retrySource == null) {
                executionService.executePage(requireNotNull(continuation)) { posts ->
                    reduce(SearchStateChange.PagePartial(request.id, posts))
                }
            } else executionService.retrySource(
                request.query, request.sourceScope, sourcesFor(request.sourceScope), continuation, retrySource,
            )
            coroutineContext.ensureActive()
            reduce(SearchStateChange.PageResult(request.id, result))
        }
    }

    fun cancelActiveRequest() {
        val requestId = state.value.execution.activeRequestId
        if (requestId != null) settlement.superseded()
        activeRequestJob?.cancel(CancellationException("Search route request cancelled"))
        activeRequestJob = null
        requestId?.let { reduce(SearchStateChange.RequestCancelled(it)) }
    }

    private companion object {
        const val ROOT_REQUEST_TIMEOUT_MESSAGE = "Search timed out. Check your connection and try again."
    }
}
