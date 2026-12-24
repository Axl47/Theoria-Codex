package com.theoriacodex.app.ui

import android.os.Bundle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.ROUTE_SHARED_CONSUMED
import com.theoriacodex.app.series.SeriesPageLink
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.app.series.sharedFocus
import com.theoriacodex.domain.series.SeriesId

private val SERIES_ROUTES = setOf(AppRoute.Series, AppRoute.SharedSeries)
private val EXTENSIONS_ROUTES = setOf(AppRoute.Extensions, AppRoute.SharedExtensions)

internal fun NavController.returnHome() {
    if (currentDestination?.route == AppRoute.Home || popBackStack(AppRoute.Home, inclusive = false)) return
    navigate(AppRoute.Home) {
        popUpTo(graph.findStartDestination().id)
        launchSingleTop = true
    }
}

internal fun NavController.closeViewers() {
    while (currentDestination?.route == AppRoute.Viewer && popBackStack()) Unit
}

internal fun NavController.openCreatorPage(closingViewer: Boolean) {
    if (closingViewer && currentDestination?.route == AppRoute.Viewer) popBackStack()
    val replaces = currentDestination?.route == AppRoute.CreatorProfile
    navigate(AppRoute.CreatorProfile) {
        if (replaces) popUpTo(AppRoute.CreatorProfile) { inclusive = true }
    }
}

internal fun NavController.openExtensionsPage(page: ExtensionsSubpage?, extension: String?) =
    navigate(AppRoute.extensions(page, extension = extension)) { launchSingleTop = extension == null }

internal fun NavController.openSharedRepoPage(url: String) {
    if (currentDestination?.route in EXTENSIONS_ROUTES) popBackStack()
    navigate(AppRoute.extensions(ExtensionsSubpage.REPOS, addRepo = url))
}

internal fun NavController.openSharedSeriesPage(id: SeriesId, focus: SharedEntryFocus?, webUrl: String?) {
    val top = currentBackStackEntry
    val arguments = top?.arguments
    if (top != null && arguments != null && top.destination.route in SERIES_ROUTES && arguments.isSeries(id)) {
        val shownFocus = arguments.sharedFocus()?.takeUnless { top.savedStateHandle.get<Boolean>(ROUTE_SHARED_CONSUMED) == true }
        val sameLink = arguments.getString("link") != null && arguments.getString("sharedWeb") == webUrl
        if (sameLink && shownFocus == focus) return
        popBackStack()
    }
    navigate(AppRoute.series(id, shared = focus, link = SeriesPageLink(webUrl)))
}

internal fun NavController.replaceSeriesPage(entry: NavBackStackEntry, moved: SeriesId, shared: SharedEntryFocus?) {
    if (currentBackStackEntry != entry) return
    navigate(AppRoute.series(moved, shared = shared)) { popUpTo(entry.destination.id) { inclusive = true } }
}

private fun Bundle.isSeries(id: SeriesId): Boolean = getString("source") == id.source.id && getString("address") == id.address
