package com.theoriacodex.data.repository

import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind

data class ChapterArrivals(val inherited: Map<String, Long>, val chapters: List<List<SeriesEntry>>)

fun chapterArrivals(
    series: StoredSeries,
    listing: List<SeriesEntry>,
    before: Map<String, StoredSeriesEntry>,
    unlisted: List<StoredSeriesEntry>,
): ChapterArrivals {
    val rows = listing.map { Arrival(it, before[it.address]?.firstSeenAtEpochMs) }
    val fresh = rows.filter { it.stamp == null }
    if (series.series.id.source.seriesKind != SeriesKind.MANGA) return ChapterArrivals(emptyMap(), fresh.map { listOf(it.entry) })
    val delisted = unlisted.sortedBy { it.firstSeenAtEpochMs }.map { Arrival(it.entry, it.firstSeenAtEpochMs) }
    val copies = rows.copiesKnown(delisted, { it.entry.number }, { it.entry.translatorGroup })
    val (known, arriving) = fresh.chapters(copies) { it.entry.number }.partition { chapter -> chapter.any { it.stamp != null } }
    return ChapterArrivals(
        inherited = known.flatMap { chapter ->
            val stamp = chapter.mapNotNull { it.stamp }.min()
            chapter.filter { it.stamp == null }.map { it.entry.address to stamp }
        }.toMap(),
        chapters = arriving.map { chapter -> chapter.map(Arrival::entry).representativeFirst(series.preferredGroup) },
    )
}

fun List<StoredSeriesEntry>.unreadChapterArrivals(series: StoredSeries, window: LongRange): List<SeriesEntry> {
    val (listed, delisted) = partition { it.sourceOrder >= 0 }
    val arrived = listed
        .knownChapters(series.series.id.source.seriesKind, delisted, { it.firstSeenAtEpochMs }, { it.entry.number }, { it.entry.translatorGroup })
        .filter { copies -> copies.none { it.read } && copies.minOf { it.firstSeenAtEpochMs } in window }
        .flatten().mapTo(HashSet()) { it.entry.address }
    return listed.readingChapters(series).map { it.entry.entry }.filter { it.address in arrived }
}

private data class Arrival(val entry: SeriesEntry, val stamp: Long?)

private fun List<SeriesEntry>.representativeFirst(preferredGroup: String?): List<SeriesEntry> {
    val first = preferredGroup?.let { wanted -> firstInGroup(wanted) { it.translatorGroup } } ?: first()
    return listOf(first) + (this - first)
}
