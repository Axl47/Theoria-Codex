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
        val number = row.entry.number?.chapterKey
        val group = number?.let(copies::get)?.takeIf { row in it } ?: return@mapNotNull ReadingChapter(row)
        if (!emitted.add(number)) return@mapNotNull null
        ReadingChapter(group.representative(series.preferredGroup, anchored, present), group)
    }
}

fun List<StoredSeriesEntry>.copyGroups(): Map<Float, List<StoredSeriesEntry>> =
    filter { it.sourceOrder >= 0 }.copyGroups({ it.entry.number }, { it.entry.translatorGroup })

internal fun <T> Iterable<T>.copyGroups(number: (T) -> Float?, group: (T) -> String?): Map<Float, List<T>> = asSequence()
    .mapNotNull { row -> number(row)?.let { it.chapterKey to row } }
    .groupBy({ it.first }, { it.second })
    .filterValues { rows ->
        val groups = rows.map { groupLabel(group(it)) }
        rows.size > 1 && groups.none(String::isEmpty) && groups.toSet().size == rows.size
    }

internal fun <T> List<T>.copiesKnown(delisted: List<T>, number: (T) -> Float?, group: (T) -> String?): Map<Float, List<T>> {
    val carried = mapNotNullTo(HashSet()) { copyKey(number(it), group(it)) }
    val named = delisted.distinctBy { copyKey(number(it), group(it)) }.filter { row -> copyKey(number(row), group(row))?.let { it !in carried } == true }
    return (this + named).copyGroups(number, group)
}

internal fun <T> List<T>.chapters(copies: Map<Float, List<T>>, number: (T) -> Float?): List<List<T>> {
    val emitted = HashSet<Float>()
    return mapNotNull { row ->
        val key = number(row)?.chapterKey
        val group = key?.let(copies::get) ?: return@mapNotNull listOf(row)
        group.takeIf { emitted.add(key) }
    }
}

internal fun <T> List<T>.knownChapters(
    kind: SeriesKind,
    delisted: List<T>,
    firstSeen: (T) -> Long,
    number: (T) -> Float?,
    group: (T) -> String?,
): List<List<T>> {
    val copies = if (kind == SeriesKind.MANGA) copiesKnown(delisted.sortedBy(firstSeen), number, group) else emptyMap()
    return chapters(copies, number)
}

private fun copyKey(number: Float?, group: String?): Pair<Float, String>? =
    number?.let { key -> groupLabel(group).takeIf(String::isNotEmpty)?.let { key.chapterKey to it } }

private fun List<StoredSeriesEntry>.representative(
    preferredGroup: String?,
    anchored: StoredSeriesEntry?,
    present: Set<String>,
): StoredSeriesEntry {
    anchored?.takeIf { it in this }?.let { return it }
    val downloaded = filter { it.entry.address in present }
    return preferredGroup?.let(downloaded::byGroup)
        ?: downloaded.firstOrNull()
        ?: preferredGroup?.let(::byGroup)
        ?: anchored?.entry?.translatorGroup?.let(::byGroup)
        ?: firstOrNull { it.hasProgress }
        ?: first()
}

private fun List<StoredSeriesEntry>.byGroup(group: String): StoredSeriesEntry? = firstInGroup(group) { it.entry.translatorGroup }

fun groupLabel(group: String?): String = group?.trim(' ').orEmpty()

fun <T> List<T>.firstInGroup(wanted: String, group: (T) -> String?): T? {
    val label = groupLabel(wanted)
    return firstOrNull { groupLabel(group(it)) == label }
        ?: matchKey(label).takeIf(String::isNotEmpty)?.let { key -> firstOrNull { matchKey(groupLabel(group(it))) == key } }
}

private val Float.chapterKey: Float get() = this + 0f
