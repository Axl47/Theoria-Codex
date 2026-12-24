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
    var editingSavedSearchId: String?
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
    private val screen: BranchSearchPersistence = BranchSearchPersistence(coordinator, savedStateHandle),
) : SearchPersistence by screen {
    private val durableScroll = coordinator.scrollPersistence(scrollDispatcher, scrollDelayMs)

    override suspend fun initialize(): SearchInitialization {
        val stored = coordinator.initializeRoute()
        if (savedDraft == SavedSearchDraft(stored.query, stored.sourceScope)) return stored
        return screen.restoredOver(stored)?.takeIf { it.sourceScope is SearchSourceScope.Temporary } ?: stored
    }

    override suspend fun restoredScroll(query: SearchQueryUiState): SearchScrollState? =
        savedScroll ?: coordinator.restoreSearchScrollState(query.appliedQueryHash, query.appliedSourceScope)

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
    override val savedScroll: SearchScrollState? get() = savedStateHandle.savedSearchScrollState()

    override val savedDraft: SavedSearchDraft?
        get() = savedQuery(SearchSavedStateKeys.DRAFT_QUERY)?.let { SavedSearchDraft(it, savedScope(DRAFT_SOURCES)) }

    override var editingSavedSearchId: String?
        get() = savedStateHandle[EDITING_SAVED_SEARCH]
        set(id) { savedStateHandle[EDITING_SAVED_SEARCH] = id }

    override var inboxOpenedSearches: Set<String>
        get() = savedStateHandle.get<ArrayList<String>>(INBOX_OPENED).orEmpty().toSet()
        set(ids) { savedStateHandle[INBOX_OPENED] = ArrayList(ids) }

    override val awaitsOpeningAction: Boolean
        get() = !savedStateHandle.contains(APPLIED_QUERY) && !savedStateHandle.contains(USER_EDITED)

    override suspend fun initialize(): SearchInitialization {
        val defaults = coordinator.initializeRoute(restorePrevious = false)
        return restoredOver(defaults) ?: defaults
    }

    fun restoredOver(defaults: SearchInitialization): SearchInitialization? {
        val query = savedQuery(APPLIED_QUERY) ?: return null
        val scope = savedScope(APPLIED_SOURCES)?.takeIf { defaults.availableSources.containsAll(it.explicitSources) } ?: return null
        return defaults.copy(query = query, sourceScope = scope, hasExecutedSearch = true, validationMessage = null)
    }

    override fun saveDraft(query: SearchQueryUiState) {
        saveQuery(SearchSavedStateKeys.DRAFT_QUERY, query.draft)
        saveScope(DRAFT_SOURCES, query.draftSourceScope)
    }

    override fun keepUserEdit() {
        savedStateHandle[USER_EDITED] = true
    }

    override fun saveScroll(scroll: SearchScrollState) {
        savedStateHandle[SearchSavedStateKeys.SCROLL_INDEX] = scroll.firstVisibleItemIndex
        savedStateHandle[SearchSavedStateKeys.SCROLL_OFFSET] = scroll.firstVisibleItemOffsetPx
    }

    override fun saveAcceptedSearch(query: SearchQueryUiState) {
        saveQuery(APPLIED_QUERY, query.applied)
        saveScope(APPLIED_SOURCES, query.appliedSourceScope)
    }

    private fun saveQuery(key: String, query: Query) {
        savedStateHandle[key] = SearchSavedQueryCodec.encode(query)
    }

    private fun savedQuery(key: String): Query? = savedStateHandle.get<String>(key)?.let(SearchSavedQueryCodec::decode)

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
        const val EDITING_SAVED_SEARCH = "editing_saved_search"
        const val INBOX_OPENED = "inbox_opened"
    }
}
