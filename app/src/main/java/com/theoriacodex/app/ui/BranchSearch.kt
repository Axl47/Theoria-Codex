package com.theoriacodex.app.ui

import com.theoriacodex.app.search.SearchSavedQueryCodec
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.data.repository.RecentSearchEntry

internal fun TheoriaShell.openBranchSearch(entry: RecentSearchEntry) {
    engageReplayed(entry)
    backStack.push(AppScreen.BranchSearch(query = SearchSavedQueryCodec.encode(entry.query)))
}

internal fun TheoriaShell.findArt(title: String) = backStack.push(AppScreen.BranchSearch(title = title))

internal fun AppScreen.BranchSearch.openingAction(): SearchAction {
    val saved = query?.takeIf { title == null }?.let(SearchSavedQueryCodec::decode)
    return if (saved == null) SearchAction.StartTitleSearch(title.orEmpty()) else SearchAction.ApplyHistoricalQuery(saved)
}
