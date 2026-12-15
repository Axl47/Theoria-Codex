package com.theoriacodex.app.ui

import androidx.navigation.NavBackStackEntry
import com.theoriacodex.app.search.SearchSavedQueryCodec
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.data.repository.RecentSearchEntry

internal fun TheoriaShell.openBranchSearch(entry: RecentSearchEntry) {
    engageReplayed(entry)
    val query = SearchSavedQueryCodec.encode(entry.query)
    navController.navigate(AppRoute.BranchSearch)
    navController.currentBackStackEntry?.savedStateHandle?.set(QUERY, query)
}

internal fun TheoriaShell.findArt(title: String) {
    navController.navigate(AppRoute.BranchSearch)
    navController.currentBackStackEntry?.savedStateHandle?.set(TITLE, title)
}

internal fun NavBackStackEntry.branchSearchAction(): SearchAction {
    val title = savedStateHandle.get<String>(TITLE)
    if (title != null) return SearchAction.StartTitleSearch(title)
    val query = savedStateHandle.get<String>(QUERY)?.let(SearchSavedQueryCodec::decode)
    return if (query == null) SearchAction.StartTitleSearch("") else SearchAction.ApplyHistoricalQuery(query)
}

private const val QUERY = "trail-query"
private const val TITLE = "series-title"
