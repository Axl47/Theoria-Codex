package com.theoriacodex.app.ui.trails

import com.theoriacodex.app.recents.recentSearchPresentation
import com.theoriacodex.app.search.searchExecutionKey
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.viewer.TrailSearchActions
import com.theoriacodex.data.repository.MAX_SAVED_SEARCH_NAME_LENGTH
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.replaysAs
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey

internal fun trailSearchEntry(query: Query) =
    RecentSearchEntry(query, searchExecutionKey(query, SearchSourceScope.fromQuery(query)), System.currentTimeMillis())

internal fun List<SavedSearchEntry>.isTrailSearchSaved(query: Query): Boolean {
    val entry = trailSearchEntry(query)
    return any { it.search.replaysAs(entry) }
}

internal fun TheoriaShell.saveTrailSearch(query: Query) {
    if (savedSearches.isTrailSearchSaved(query)) return
    val entry = trailSearchEntry(query)
    owners.savedSearches.save(recentSearchPresentation(entry).title.take(MAX_SAVED_SEARCH_NAME_LENGTH), entry)
}

internal fun openTrailSearch(query: Query, available: Set<SourceKey>, open: (RecentSearchEntry) -> Unit, toast: (String) -> Unit) {
    val source = (query.mode as? QueryMode.Source)?.source
    if (source != null && source !in available) toast("${source.displayName()} source is unavailable") else open(trailSearchEntry(query))
}

internal fun TheoriaShell.trailSearchActions() = TrailSearchActions(
    save = ::saveTrailSearch,
    open = { query -> openTrailSearch(query, sources.registry.availableSources(), ::openHistoricalSearch, ::toast) },
    isSaved = { query -> savedSearches.isTrailSearchSaved(query) },
)
