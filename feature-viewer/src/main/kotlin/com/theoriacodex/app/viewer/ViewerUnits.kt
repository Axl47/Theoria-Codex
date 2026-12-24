package com.theoriacodex.app.viewer

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout

internal class ViewerMediaPager(val state: PagerState, val units: ViewerUnits)

@Immutable
internal class ViewerUnits(private val leads: IntArray, val mediaCount: Int) {
    val count: Int get() = leads.size

    fun unitOf(media: Int): Int {
        if (media >= mediaCount) return count
        val found = leads.binarySearch(media.coerceAtLeast(0))
        return if (found >= 0) found else maxOf(0, -found - 2)
    }

    fun leadOf(unit: Int): Int = leads.getOrElse(unit) { mediaCount }

    fun lastOf(unit: Int): Int = leadOf(unit + 1) - 1

    fun sizeOf(unit: Int): Int = leadOf(unit + 1) - leadOf(unit)

    fun partnerOf(unit: Int): Int? = (leadOf(unit) + 1).takeIf { sizeOf(unit) == 2 }

    fun paintedEnd(page: ViewerPageState, selected: Int): Int {
        val unit = unitOf(selected)
        val painted = unit < count && (leadOf(unit)..lastOf(unit)).all { page.media.getOrNull(it)?.ready == true }
        return if (painted) maxOf(selected, lastOf(unit)) else selected
    }

    override fun equals(other: Any?): Boolean = other is ViewerUnits && mediaCount == other.mediaCount && leads.contentEquals(other.leads)

    override fun hashCode(): Int = 31 * leads.contentHashCode() + mediaCount
}

internal fun unitsOf(page: ViewerPageState?): ViewerUnits = viewerUnits(page?.media?.size ?: 0)

internal fun viewerUnits(page: ViewerPageState, layout: PageLayout): ViewerUnits =
    viewerUnits(page.media.size, layout) { pairable(page.media[it]) }

internal fun ViewerScreenConfig.shownUnits(page: ViewerPageState, series: ViewerSeries?, landscape: Boolean): ViewerUnits =
    viewerUnits(page, shownPageLayout(page, series, landscape))

internal fun ViewerScreenConfig.shownPageLayout(page: ViewerPageState, series: ViewerSeries?, landscape: Boolean): PageLayout =
    pageLayouts[page.post.id]?.takeIf { spreadsApply(page, series, landscape) } ?: PageLayout.SINGLE

internal fun ViewerScreenConfig.spreadsApply(page: ViewerPageState, series: ViewerSeries?, landscape: Boolean): Boolean =
    landscape && series !is ViewerSeries.Watching && readingModeOf(page, series) != GalleryReadingMode.VERTICAL &&
        (0 until page.media.lastIndex).any { page.media[it].kind == ViewerMediaKind.IMAGE && page.media[it + 1].kind == ViewerMediaKind.IMAGE }

private const val PORTRAIT_MAX_ASPECT_RATIO = 1f

private fun pairable(media: ViewerMediaState): Boolean {
    if (media.kind != ViewerMediaKind.IMAGE || media.everFailed || media.failure != null) return false
    val shape = media.shape ?: return true
    return !shape.moves && shape.aspectRatio <= PORTRAIT_MAX_ASPECT_RATIO
}

@Composable
internal fun rememberViewerUnits(page: ViewerPageState, layout: PageLayout, held: Boolean): ViewerUnits {
    val current = remember(page.media, layout) { viewerUnits(page, layout) }
    val shown = remember(layout) { arrayOf(current) }
    if (!held || shown[0].mediaCount != page.media.size) shown[0] = current
    return shown[0]
}

internal fun viewerUnits(
    mediaCount: Int,
    layout: PageLayout = PageLayout.SINGLE,
    pairable: (Int) -> Boolean = { false },
): ViewerUnits {
    val leads = ArrayList<Int>(mediaCount)
    var lead = 0
    while (lead < mediaCount) {
        leads += lead
        val alone = layout == PageLayout.SINGLE || (lead == 0 && layout == PageLayout.SPREAD_COVER_ALONE)
        lead += if (!alone && lead + 1 < mediaCount && pairable(lead) && pairable(lead + 1)) 2 else 1
    }
    return ViewerUnits(leads.toIntArray(), mediaCount)
}
