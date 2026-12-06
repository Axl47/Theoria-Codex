package com.theoriacodex.data.repository

import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind

data class ReadingChapter(val entry: StoredSeriesEntry, val copies: List<StoredSeriesEntry> = listOf(entry)) {
    val done: Boolean get() = copies.any { it.read }
    val addresses: List<String> get() = copies.map { it.entry.address }
}

fun List<StoredSeriesEntry>.readingChapters(
    series: StoredSeries,
    anchor: String? = series.lastOpenedEntry,
    present: Set<String> = emptySet(),
): List<ReadingChapter> {
    val ordered = inReadingOrder()
    if (series.series.id.source.seriesKind != SeriesKind.MANGA) return ordered.map { ReadingChapter(it) }
    val copies = ordered.copyGroups()
    if (copies.isEmpty()) return ordered.map { ReadingChapter(it) }
    val anchored = ordered.firstOrNull { it.entry.address == anchor }
    val emitted = HashSet<Float>()
    return ordered.mapNotNull { row ->
        val number = row.entry.number
        val group = number?.let(copies::get)?.takeIf { row in it } ?: return@mapNotNull ReadingChapter(row)
        if (!emitted.add(number)) return@mapNotNull null
        ReadingChapter(group.representative(series.preferredGroup, anchored, present), group)
    }
}

fun List<StoredSeriesEntry>.copyGroups(): Map<Float, List<StoredSeriesEntry>> = asSequence()
    .filter { it.sourceOrder >= 0 && it.entry.number != null }
    .groupBy { it.entry.number!! }
    .filterValues { rows ->
        val groups = rows.map { it.entry.translatorGroup?.trim().orEmpty() }
        rows.size > 1 && groups.none(String::isEmpty) && groups.toSet().size == rows.size
    }

private fun List<StoredSeriesEntry>.representative(
    preferredGroup: String?,
    anchored: StoredSeriesEntry?,
    present: Set<String>,
): StoredSeriesEntry {
    anchored?.takeIf { it in this }?.let { return it }
    val preferred = preferredGroup?.let(::byGroup)
    val downloaded = filter { it.entry.address in present }
    return preferred?.takeIf { it in downloaded }
        ?: downloaded.firstOrNull()
        ?: preferred
        ?: anchored?.entry?.translatorGroup?.let(::byGroup)
        ?: firstOrNull { it.hasProgress }
        ?: first()
}

private fun List<StoredSeriesEntry>.byGroup(group: String): StoredSeriesEntry? {
    val wanted = group.trim()
    return firstOrNull { it.entry.translatorGroup?.trim() == wanted }
        ?: matchKey(wanted).takeIf(String::isNotEmpty)?.let { key -> firstOrNull { it.entry.translatorGroup?.let(::matchKey) == key } }
}

fun List<StoredSeriesEntry>.chapterCopies(): List<List<StoredSeriesEntry>> {
    val copies = copyGroups()
    if (copies.isEmpty()) return map(::listOf)
    val emitted = HashSet<Float>()
    return mapNotNull { row ->
        val group = row.entry.number?.let(copies::get)?.takeIf { row in it } ?: return@mapNotNull listOf(row)
        group.takeIf { emitted.add(row.entry.number!!) }
    }
}
