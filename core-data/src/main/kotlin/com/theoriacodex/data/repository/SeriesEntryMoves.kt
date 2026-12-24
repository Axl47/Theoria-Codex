package com.theoriacodex.data.repository

import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.addressInSeason
import com.theoriacodex.domain.series.inSeason

fun changesGrouping(shown: List<StoredSeriesEntry>, listing: List<SeriesEntry>): Boolean =
    shown.isNotEmpty() && shown.all { it.entry.inSeason } != listing.all(SeriesEntry::inSeason)

fun movedEntries(listing: List<SeriesEntry>, known: Map<String, StoredSeriesEntry>): Map<String, StoredSeriesEntry> {
    val (kept, added) = listing.partition { known[it.address]?.moved == false }
    val listed = listing.mapTo(HashSet()) { it.address }
    return movedEntries(kept, added, known.values.filter { !it.moved && it.entry.address !in listed })
}

internal fun movedEntries(kept: List<SeriesEntry>, added: List<SeriesEntry>, dropped: List<StoredSeriesEntry>): Map<String, StoredSeriesEntry> {
    val sameShape = pairedOnce(kept, added, dropped) { it.shaped(it.release) }
    val paired = sameShape.values.toHashSet()
    val (seasonal, flat) = added.filter { it.address !in sameShape }.partition(SeriesEntry::inSeason)
    val (wasSeasonal, wasFlat) = dropped.filter { it !in paired }.partition { it.entry.inSeason }
    val numbers = (kept + added).mapNotNull(SeriesEntry::releaseInAnySeason)
    val numbersRepeat = numbers.size != numbers.toSet().size
    return sameShape + regroupedEntries(kept, seasonal, wasFlat, numbersRepeat) + regroupedEntries(kept, flat, wasSeasonal, numbersRepeat)
}

fun List<StoredSeriesEntry>.progressHolders(): Map<String, StoredSeriesEntry> {
    val (moved, own) = partition { it.moved }
    val holders = own.associateBy { it.entry.address }
    if (moved.isEmpty()) return holders
    val listed = own.filter { it.sourceOrder >= 0 }
    val numbers = listed.mapNotNull { it.entry.releaseInAnySeason() }
    val numbersRepeat = numbers.size != numbers.toSet().size
    val sameShape = listed.once { it.shaped(it.release) }
    val byAddress = listed.once { it.inSeason to it.addressInSeason }
    val byNumber = if (numbersRepeat) emptyMap() else listed.once { it.shaped(it.releaseInAnySeason()) }
    return holders + moved.associate { row ->
        val entry = row.entry
        val holder = sameShape[entry.shaped(entry.release)]
            ?: byAddress[!entry.inSeason to entry.addressInSeason]
            ?: byNumber[entry.shaped(entry.releaseInAnySeason(), !entry.inSeason)]
        entry.address to (holder ?: row)
    }
}

private fun SeriesEntry.shaped(release: Release?, seasonal: Boolean = inSeason): Pair<Boolean, Release>? = release?.let { seasonal to it }

private fun <K : Any> List<StoredSeriesEntry>.once(key: (SeriesEntry) -> K?): Map<K?, StoredSeriesEntry> =
    groupBy { key(it.entry) }.filter { (shared, rows) -> shared != null && rows.size == 1 }.mapValues { it.value.single() }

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
