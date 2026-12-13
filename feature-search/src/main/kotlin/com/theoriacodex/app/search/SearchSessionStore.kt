package com.theoriacodex.app.search

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.search.state.SearchQueryUiState
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey

internal class SearchSessionStore(private val savedStateHandle: SavedStateHandle) {
    val savedScroll: SearchScrollState? get() = savedStateHandle.savedSearchScrollState()

    fun savedDraft(): Query? =
        savedStateHandle.get<String>(SearchSavedStateKeys.DRAFT_QUERY)?.let(SearchSavedQueryCodec::decode)

    fun saveScroll(scroll: SearchScrollState) {
        savedStateHandle[SearchSavedStateKeys.SCROLL_INDEX] = scroll.firstVisibleItemIndex
        savedStateHandle[SearchSavedStateKeys.SCROLL_OFFSET] = scroll.firstVisibleItemOffsetPx
    }

    fun saveDraft(query: SearchQueryUiState) {
        if (query.draftSourceScope is SearchSourceScope.Temporary) {
            if (hasBranchQuery) savedStateHandle.remove<String>(SearchSavedStateKeys.DRAFT_QUERY)
            return
        }
        savedStateHandle[SearchSavedStateKeys.DRAFT_QUERY] = SearchSavedQueryCodec.encode(query.draft)
    }

    val hasBranchQuery: Boolean get() = savedStateHandle.contains(BRANCH_QUERY)

    fun saveBranch(query: SearchQueryUiState) {
        savedStateHandle[BRANCH_QUERY] = SearchSavedQueryCodec.encode(query.applied)
        savedStateHandle[BRANCH_SOURCES] = ArrayList(query.appliedSourceScope.explicitSources.map { it.id })
    }

    fun restoreBranch(initialization: SearchInitialization): SearchInitialization {
        val query = savedStateHandle.get<String>(BRANCH_QUERY)?.let(SearchSavedQueryCodec::decode) ?: return initialization
        val ids = savedStateHandle.get<ArrayList<String>>(BRANCH_SOURCES).orEmpty()
        val sources = ids.mapNotNull(SourceKey::parse)
        if (sources.size != ids.size || !initialization.availableSources.containsAll(sources)) return initialization
        return initialization.copy(query = query, sourceScope = SearchSourceScope.fromSources(sources), hasExecutedSearch = true)
    }
}

private const val BRANCH_QUERY = "branch_applied"
private const val BRANCH_SOURCES = "branch_sources"
