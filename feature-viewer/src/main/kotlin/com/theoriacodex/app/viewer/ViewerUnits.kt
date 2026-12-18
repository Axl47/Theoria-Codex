package com.theoriacodex.app.viewer

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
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

    override fun equals(other: Any?): Boolean = other is ViewerUnits && mediaCount == other.mediaCount && leads.contentEquals(other.leads)

    override fun hashCode(): Int = 31 * leads.contentHashCode() + mediaCount
}

internal fun unitsOf(page: ViewerPageState?): ViewerUnits = viewerUnits(page?.media?.size ?: 0)

private const val PORTRAIT_MAX_ASPECT_RATIO = 1f

private fun pairable(media: ViewerMediaState, session: ViewerImageSession): Boolean {
    if (media.kind != ViewerMediaKind.IMAGE || media.failure != null || media.ref in session.failedImages) return false
    val shape = session.shapes[media.ref] ?: return true
    return !shape.moves && shape.aspectRatio <= PORTRAIT_MAX_ASPECT_RATIO
}

@Composable
internal fun rememberViewerUnits(
    page: ViewerPageState,
    layout: PageLayout,
    session: ViewerImageSession,
    held: Boolean,
): ViewerUnits {
    val current by remember(page.media, layout) {
        derivedStateOf(structuralEqualityPolicy()) {
            viewerUnits(page.media.size, layout) { pairable(page.media[it], session) }
        }
    }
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
