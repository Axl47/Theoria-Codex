package com.theoriacodex.app.series

import android.os.Bundle
import com.theoriacodex.app.ui.AppRoute
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.openSharedSite
import com.theoriacodex.app.ui.components.sharePostLink
import com.theoriacodex.app.viewer.SeriesShareSpot
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.domain.links.TheoriaShareLink
import com.theoriacodex.domain.links.TheoriaShareLinkParse
import com.theoriacodex.domain.links.TheoriaShareLinks
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.seriesWebUrl
import kotlinx.coroutines.launch

internal data class SeriesShare(val label: String, val url: String)

internal fun seriesShare(series: Series, webUrl: String? = null, entry: SeriesEntry? = null, spot: SeriesShareSpot? = null): SeriesShare? {
    val number = entry?.number?.takeIf { it.isFinite() && it >= 0f }
    val page = (spot as? SeriesShareSpot.Page)?.page
    val seconds = (spot as? SeriesShareSpot.Position)?.positionMs?.div(MS_PER_SECOND)?.takeIf { it > 0 }
    val link = TheoriaShareLinks.normalizeSeriesForShare(
        TheoriaShareLink.Series(
            source = series.id.source,
            address = series.id.address,
            title = series.title,
            entryAddress = entry?.address,
            entryNumber = number,
            page = page,
            positionSeconds = seconds,
            webUrl = webUrl,
        ),
    )
    val url = encodedOrNull(link) ?: link.webUrl ?: return null
    val spotLabel = sharedEntrySpot(series.id.source.seriesKind, SharedEntryFocus(entryNumber = number, page = page, positionSeconds = seconds))
    return SeriesShare(listOfNotNull(link.title, spotLabel).joinToString(" · "), url)
}

internal fun shareExtensionRepoLink(repo: ExtensionRepo): String? = encodedOrNull(TheoriaShareLink.ExtensionRepo(repo.url))

private fun encodedOrNull(link: TheoriaShareLink): String? = try {
    TheoriaShareLinks.encode(link)
} catch (_: IllegalArgumentException) {
    null
}

internal fun TheoriaShell.shareSeries(share: SeriesShare?) {
    if (share == null) toast(SHARE_FAILED) else sharePostLink(appContext, share.url, share.label)
}

internal fun TheoriaShell.shareRepo(repo: ExtensionRepo) {
    shareExtensionRepoLink(repo)?.let { sharePostLink(appContext, it, REPO_SHARE_LABEL) } ?: toast(SHARE_FAILED)
}

internal suspend fun SeriesRepository.rememberShared(link: TheoriaShareLink.Series): SeriesId {
    val id = SeriesId(link.source, link.address)
    storeIfAbsent(Series(id, link.title))
    return id
}

internal fun TheoriaShareLink.Series.focus(): SharedEntryFocus? =
    SharedEntryFocus(entryAddress, entryNumber, page, positionSeconds).takeIf { it.hasTarget }

internal suspend fun TheoriaShell.openShareLink(raw: String): Boolean {
    when (val parsed = TheoriaShareLinks.parse(raw)) {
        TheoriaShareLinkParse.NotAShareLink -> return false
        TheoriaShareLinkParse.UnsupportedVersion -> toast("Update Theoria Codex to open this link")
        TheoriaShareLinkParse.Invalid -> toast("Invalid Theoria link")
        is TheoriaShareLinkParse.Matched -> when (val link = parsed.link) {
            is TheoriaShareLink.ExtensionRepo -> openSharedRepo(link)
            is TheoriaShareLink.Series -> openSharedSeries(link)
            is TheoriaShareLink.CustomSite -> openSharedSite(link)
        }
    }
    return true
}

private fun TheoriaShell.openSharedRepo(link: TheoriaShareLink.ExtensionRepo) {
    if (container.series == null) return toast("Extensions are unavailable")
    if (navController.currentBackStackEntry?.destination?.route in EXTENSIONS_ROUTES) navController.popBackStack()
    navController.navigate(AppRoute.extensions(ExtensionsSubpage.REPOS, addRepo = link.url))
}

private suspend fun TheoriaShell.openSharedSeries(link: TheoriaShareLink.Series) {
    val series = container.series ?: return toast("Series are unavailable")
    val id = series.repository.rememberShared(link)
    val focus = link.focus()
    val top = navController.currentBackStackEntry
    val arguments = top?.arguments
    if (top != null && arguments != null && top.destination.route in SERIES_ROUTES && arguments.isSeries(id)) {
        val shownFocus = arguments.sharedFocus()?.takeUnless { top.savedStateHandle.get<Boolean>(ROUTE_SHARED_CONSUMED) == true }
        val sameLink = arguments.getString("link") != null && arguments.getString("sharedWeb") == link.webUrl
        if (sameLink && shownFocus == focus) return
        navController.popBackStack()
    }
    navController.navigate(AppRoute.series(id, shared = focus, link = SeriesPageLink(link.webUrl)))
}

private fun Bundle.isSeries(id: SeriesId): Boolean = getString("source") == id.source.id && getString("address") == id.address

private val SERIES_ROUTES = setOf(AppRoute.Series, AppRoute.SharedSeries)
private val EXTENSIONS_ROUTES = setOf(AppRoute.Extensions, AppRoute.SharedExtensions)

internal fun TheoriaShell.shareSeriesEntry(session: ViewerSession, post: Post, spot: SeriesShareSpot?) {
    val series = container.series ?: return
    val id = seriesIdOf(session.context.queryHash) ?: return
    scope.launch {
        val stored = series.repository.series(id) ?: return@launch
        val entry = series.repository.storedEntry(id, post.id.sourcePostId)?.entry ?: SeriesEntry(post.id.sourcePostId, post.title.orEmpty())
        val source = series.loadedSources().firstOrNull { it.key == id.source }
        shareSeries(seriesShare(stored.series, seriesWebUrl(source, stored.series), entry, spot))
    }
}

internal data class SharedStart(val pageIndex: Int?, val positionMs: Long?)

internal fun sharedStart(focus: SharedEntryFocus, address: String): SharedStart =
    if (focus.entryAddress == address) {
        SharedStart(focus.page?.takeIf { it >= 1 }?.minus(1), focus.positionSeconds?.takeIf { it >= 0L }?.times(MS_PER_SECOND))
    } else {
        SharedStart(pageIndex = 0, positionMs = 0L)
    }

internal const val MS_PER_SECOND = 1_000L
internal const val SHARE_FAILED = "Couldn't create share link"
private const val REPO_SHARE_LABEL = "Extension repo"
