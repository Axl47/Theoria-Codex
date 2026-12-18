package com.theoriacodex.data.repository

import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.addressInSeason
import com.theoriacodex.domain.series.inSeason

fun changesGrouping(shown: List<StoredSeriesEntry>, listing: List<SeriesEntry>): Boolean =
    shown.isNotEmpty() && shown.all { it.entry.inSeason } != listing.all(SeriesEntry::inSeason)

fun movedEntries(listing: List<SeriesEntry>, known: Map<String, StoredSeriesEntry>, dropped: List<StoredSeriesEntry>): Map<String, StoredSeriesEntry> {
    val (kept, added) = listing.partition { known[it.address]?.let { row -> row.sourceOrder != SERIES_ENTRY_MOVED_ORDER } == true }
    return movedEntries(kept, added, dropped)
}

internal fun movedEntries(kept: List<SeriesEntry>, added: List<SeriesEntry>, dropped: List<StoredSeriesEntry>): Map<String, StoredSeriesEntry> {
    val sameShape = pairedOnce(kept, added, dropped) { entry -> entry.release?.let { entry.inSeason to it } }
    val paired = sameShape.values.toHashSet()
    val (seasonal, flat) = added.filter { it.address !in sameShape }.partition(SeriesEntry::inSeason)
    val (wasSeasonal, wasFlat) = dropped.filter { it !in paired }.partition { it.entry.inSeason }
    val numbers = (kept + added).mapNotNull(SeriesEntry::releaseInAnySeason)
    val numbersRepeat = numbers.size != numbers.toSet().size
    return sameShape + regroupedEntries(kept, seasonal, wasFlat, numbersRepeat) + regroupedEntries(kept, flat, wasSeasonal, numbersRepeat)
}

private fun regroupedEntries(
    kept: List<SeriesEntry>,
    added: List<SeriesEntry>,
    dropped: List<StoredSeriesEntry>,
    numbersRepeat: Boolean,
): Map<String, StoredSeriesEntry> {
    val byAddress = pairedOnce(kept, added, dropped) { it.addressInSeason }
    if (numbersRepeat) return byAddress
    val paired = byAddress.values.toHashSet()
    val numbered = dropped.filter { it !in paired && it.sourceOrder >= 0 && it.entry.release != null }
    val byNumber = pairedOnce(kept, added.filter { it.address !in byAddress }, numbered, SeriesEntry::releaseInAnySeason)
    return byAddress + byNumber.takeIf { it.size == numbered.size }.orEmpty()
}

private fun SeriesEntry.releaseInAnySeason(): Release? = release?.copy(season = null)

private fun <K : Any> pairedOnce(
    kept: List<SeriesEntry>,
    added: List<SeriesEntry>,
    dropped: List<StoredSeriesEntry>,
    key: (SeriesEntry) -> K?,
): Map<String, StoredSeriesEntry> {
    val taken = kept.mapNotNullTo(HashSet(), key)
    val droppedBy = dropped.groupBy { key(it.entry) }
    return added.groupBy(key).mapNotNull { (shared, entries) ->
        val before = droppedBy[shared]?.singleOrNull()
        if (shared == null || shared in taken || before == null) null else entries.singleOrNull()?.let { it.address to before }
    }.toMap()
}
