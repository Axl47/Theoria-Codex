package com.theoriacodex.app.viewer

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Immutable
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.domain.model.PageLayout

internal class ViewerMediaPager(val state: PagerState, val units: ViewerUnits)

@Immutable
internal class ViewerUnits(private val leads: IntArray, private val mediaCount: Int) {
    val count: Int get() = leads.size

    fun unitOf(media: Int): Int {
        if (media >= mediaCount) return count
        val found = leads.binarySearch(media.coerceAtLeast(0))
        return if (found >= 0) found else maxOf(0, -found - 2)
    }

    fun leadOf(unit: Int): Int = leads.getOrElse(unit) { mediaCount }

    override fun equals(other: Any?): Boolean = other is ViewerUnits && mediaCount == other.mediaCount && leads.contentEquals(other.leads)

    override fun hashCode(): Int = 31 * leads.contentHashCode() + mediaCount
}

internal fun unitsOf(page: ViewerPageState?): ViewerUnits = viewerUnits(page?.media?.size ?: 0)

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
