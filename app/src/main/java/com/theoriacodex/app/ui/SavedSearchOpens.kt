package com.theoriacodex.app.ui

import com.theoriacodex.app.checks.engageSearch
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.newestFirst
import com.theoriacodex.data.repository.replaying
import kotlinx.coroutines.launch

internal fun TheoriaShell.openSearch(entry: RecentSearchEntry, play: Boolean = false, scope: SearchScope = currentSearch) {
    engageReplayed(entry)
    openHistoricalSearch(entry, play, scope)
}

internal fun TheoriaShell.openFromInbox(saved: SavedSearchEntry) {
    engageReplayed(saved.search)
    val search = saved.newestFirst().search
    currentSearch.dispatchOrQueue(SearchAction.ApplyHistoricalQuery(search.query, search.replayScope(), fromInbox = saved.id))
    showSearch()
}

internal fun TheoriaShell.engageReplayed(entry: RecentSearchEntry) {
    val saved = savedSearches.replaying(entry)
    if (saved.isNotEmpty()) container.applicationScope.launch { saved.forEach { data.engageSearch(it.id) } }
}
