package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.backstack.showsSites
import com.theoriacodex.app.settings.SettingsLink
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.SeriesPageLink
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.series.SeriesId

internal inline fun AppBackStack.onTop(entry: BackStackEntry, move: AppBackStack.() -> Unit) {
    if (current.id == entry.id) move()
}

internal fun placeOf(entry: BackStackEntry, homeTab: Int): String =
    if (entry.screen == AppScreen.Home) "${entry.id}:$homeTab" else entry.id

internal fun AppBackStack.closeViewers() {
    popToLast { it != AppScreen.Viewer }
}

internal fun AppBackStack.openCreatorPage(creator: CreatorProfile, closingViewer: Boolean) {
    if (closingViewer && current.screen == AppScreen.Viewer) pop()
    if (current.screen is AppScreen.Creator) replaceTop(AppScreen.Creator(creator)) else push(AppScreen.Creator(creator))
}

internal fun AppBackStack.openExtensionsPage(page: ExtensionsSubpage?, extension: String?) {
    val target = AppScreen.Extensions(page, extension = extension)
    if ((current.screen as? AppScreen.Extensions)?.copy(addRepo = null) != target) push(target)
}

internal fun AppBackStack.openSettingsPage(link: SettingsLink) {
    val target = AppScreen.Settings(link)
    val shown = current.screen
    if (shown != target && !(target.showsSites && shown.showsSites)) push(target)
}

internal fun AppBackStack.openSiteSetupPage() {
    openSettingsPage(SettingsLink(SettingsPage.SITES))
    if (current.screen != AppScreen.SiteForm) push(AppScreen.SiteForm)
}

internal fun AppBackStack.openSharedRepoPage(url: String) {
    val shared = AppScreen.Extensions(ExtensionsSubpage.REPOS, addRepo = url)
    if (current.screen is AppScreen.Extensions) replaceTop(shared) else push(shared)
}

internal fun AppBackStack.openSharedSeriesPage(id: SeriesId, focus: SharedEntryFocus?, webUrl: String?) {
    val opened = AppScreen.Series(id, shared = focus, link = SeriesPageLink(webUrl))
    val shown = current.screen as? AppScreen.Series
    if (shown?.id != id) return push(opened)
    val shownFocus = shown.sharedFocus.takeUnless { current.marks.sharedFocusUsed }
    if (shown.link != opened.link || shownFocus != focus) replaceTop(opened)
}

internal fun AppBackStack.replaceSeriesPage(entry: BackStackEntry, moved: SeriesId, shared: SharedEntryFocus?) {
    if (current.id == entry.id) replaceTop(AppScreen.Series(moved, shared = shared))
}
