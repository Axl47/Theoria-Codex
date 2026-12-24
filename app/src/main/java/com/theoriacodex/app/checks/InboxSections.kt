package com.theoriacodex.app.checks

import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.data.checks.CheckedUnit
import com.theoriacodex.data.checks.InboxRow
import com.theoriacodex.data.checks.inboxRows
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind

internal enum class InboxSection(val title: String) {
    FOLLOWED("Followed"),
    SEARCHES("Searches"),
    SERIES("Series"),
    ANIME("Anime"),
    SKIPPED("Skipped"),
    ;

    fun isOpen(saved: Map<String, Boolean>): Boolean = saved[name] ?: (this != SKIPPED)
}

internal fun LiveUnits.inboxSections(now: Long): Map<InboxSection, List<InboxRow>> =
    inboxRows(units, alerts, now).groupBy { if (it.skipped) InboxSection.SKIPPED else sectionOf(it.unit) }.toSortedMap()

internal fun LiveUnits.sectionOf(unit: CheckedUnit): InboxSection = when (unit.kind) {
    CheckUnitKind.CREATOR -> InboxSection.FOLLOWED
    CheckUnitKind.SEARCH -> InboxSection.SEARCHES
    CheckUnitKind.SERIES -> when (series.getValue(unit.id).id.source.seriesKind) {
        SeriesKind.MANGA -> InboxSection.SERIES
        SeriesKind.ANIME -> InboxSection.ANIME
    }
}
