package com.theoriacodex.app.search

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.domain.model.Query

internal class SearchSessionStore(private val savedStateHandle: SavedStateHandle) {
    val savedScroll: SearchScrollState? get() = savedStateHandle.savedSearchScrollState()

    var inboxOpenedSearches: Set<String>
        get() = savedStateHandle.get<ArrayList<String>>(SearchSavedStateKeys.INBOX_OPENED).orEmpty().toSet()
        set(ids) { savedStateHandle[SearchSavedStateKeys.INBOX_OPENED] = ArrayList(ids) }

    fun savedDraft(): Query? =
        savedStateHandle.get<String>(SearchSavedStateKeys.DRAFT_QUERY)?.let(SearchSavedQueryCodec::decode)

    fun saveScroll(scroll: SearchScrollState) {
        savedStateHandle[SearchSavedStateKeys.SCROLL_INDEX] = scroll.firstVisibleItemIndex
        savedStateHandle[SearchSavedStateKeys.SCROLL_OFFSET] = scroll.firstVisibleItemOffsetPx
    }

    fun saveDraft(query: Query) {
        savedStateHandle[SearchSavedStateKeys.DRAFT_QUERY] = SearchSavedQueryCodec.encode(query)
    }
}
