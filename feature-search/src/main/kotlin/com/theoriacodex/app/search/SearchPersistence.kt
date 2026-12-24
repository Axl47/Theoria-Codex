package com.theoriacodex.app.search

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.search.state.SearchQueryUiState
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal data class SavedSearchDraft(val query: Query, val sourceScope: SearchSourceScope? = null)

internal interface SearchPersistence : AutoCloseable {
    val savedScroll: SearchScrollState?
    val savedDraft: SavedSearchDraft?
    var inboxOpenedSearches: Set<String>
    val awaitsOpeningAction: Boolean get() = false

    suspend fun initialize(): SearchInitialization

    suspend fun restoredScroll(query: SearchQueryUiState): SearchScrollState? = savedScroll

    fun saveDraft(query: SearchQueryUiState)

    fun keepUserEdit() {}

    fun saveScroll(scroll: SearchScrollState)

    fun saveViewedScroll(query: SearchQueryUiState, scroll: SearchScrollState) = saveScroll(scroll)

    suspend fun saveAppliedSearch(result: SearchExecutionResult) {}

    fun saveAcceptedSearch(query: SearchQueryUiState) {}

    suspend fun saveViewerContext(context: ViewerLaunchContext) {}

    override fun close() {}
}

internal class HomeSearchPersistence(
    private val coordinator: SearchCoordinator,
    savedStateHandle: SavedStateHandle,
    private val executionService: SearchExecutionService = coordinator,
    scrollDelayMs: Long = DEFAULT_SCROLL_PERSISTENCE_DELAY_MS,
    scrollDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SearchPersistence {
    private val session = SearchSessionStore(savedStateHandle)
    private val durableScroll = coordinator.scrollPersistence(scrollDispatcher, scrollDelayMs)

    override val savedScroll: SearchScrollState? get() = session.savedScroll
    override var inboxOpenedSearches: Set<String> by session::inboxOpenedSearches
    override val savedDraft: SavedSearchDraft? get() = session.savedDraft()?.let { SavedSearchDraft(it) }

    override suspend fun initialize(): SearchInitialization = coordinator.initializeRoute()

    override suspend fun restoredScroll(query: SearchQueryUiState): SearchScrollState? =
        savedScroll ?: coordinator.restoreSearchScrollState(query.appliedQueryHash, query.appliedSourceScope)

    override fun saveDraft(query: SearchQueryUiState) {
        if (query.draftSourceScope !is SearchSourceScope.Temporary) session.saveDraft(query.draft)
    }

    override fun saveScroll(scroll: SearchScrollState) = session.saveScroll(scroll)

    override fun saveViewedScroll(query: SearchQueryUiState, scroll: SearchScrollState) {
        saveScroll(scroll)
        if (query.appliedSourceScope is SearchSourceScope.Temporary) return
        val queryHash = query.appliedQueryHash.takeIf(String::isNotBlank) ?: return
        durableScroll.submit(SearchScrollPersistenceTarget(queryHash = queryHash, state = scroll))
    }

    override suspend fun saveAppliedSearch(result: SearchExecutionResult) {
        durableScroll.reset(result.executionKey) {
            executionService.persistAppliedSearch(result.query, result.sourceScope, result.executionKey)
        }
    }

    override suspend fun saveViewerContext(context: ViewerLaunchContext) {
        if (context.streamSource != ViewerStreamSource.RELATED) coordinator.setViewerLaunchContext(context)
    }

    override fun close() = durableScroll.close()

    private companion object {
        const val DEFAULT_SCROLL_PERSISTENCE_DELAY_MS = 150L
    }
}

internal class BranchSearchPersistence(
    private val coordinator: SearchCoordinator,
    private val savedStateHandle: SavedStateHandle,
) : SearchPersistence {
    private val session = SearchSessionStore(savedStateHandle)

    override val savedScroll: SearchScrollState? get() = session.savedScroll
    override var inboxOpenedSearches: Set<String> by session::inboxOpenedSearches

    override val savedDraft: SavedSearchDraft?
        get() = session.savedDraft()?.let { SavedSearchDraft(it, savedScope(DRAFT_SOURCES)) }

    override val awaitsOpeningAction: Boolean
        get() = !savedStateHandle.contains(APPLIED_QUERY) && !savedStateHandle.contains(USER_EDITED)

    override suspend fun initialize(): SearchInitialization {
        val defaults = coordinator.initializeRoute(restorePrevious = false)
        val query = savedStateHandle.get<String>(APPLIED_QUERY)?.let(SearchSavedQueryCodec::decode)
        val scope = savedScope(APPLIED_SOURCES)
        if (query == null || scope == null || !defaults.availableSources.containsAll(scope.explicitSources)) {
            return defaults
        }
        return defaults.copy(query = query, sourceScope = scope, hasExecutedSearch = true)
    }

    override fun saveDraft(query: SearchQueryUiState) {
        session.saveDraft(query.draft)
        saveScope(DRAFT_SOURCES, query.draftSourceScope)
    }

    override fun keepUserEdit() {
        savedStateHandle[USER_EDITED] = true
    }

    override fun saveScroll(scroll: SearchScrollState) = session.saveScroll(scroll)

    override fun saveAcceptedSearch(query: SearchQueryUiState) {
        savedStateHandle[APPLIED_QUERY] = SearchSavedQueryCodec.encode(query.applied)
        saveScope(APPLIED_SOURCES, query.appliedSourceScope)
    }

    private fun saveScope(key: String, scope: SearchSourceScope) {
        savedStateHandle[key] = ArrayList(scope.explicitSources.map { it.id })
    }

    private fun savedScope(key: String): SearchSourceScope? {
        val ids = savedStateHandle.get<ArrayList<String>>(key) ?: return null
        val sources = ids.mapNotNull(SourceKey::parse)
        return if (sources.size == ids.size) SearchSourceScope.fromSources(sources) else null
    }

    private companion object {
        const val APPLIED_QUERY = "branch_applied"
        const val APPLIED_SOURCES = "branch_sources"
        const val DRAFT_SOURCES = "branch_draft_sources"
        const val USER_EDITED = "branch_edited"
    }
}
