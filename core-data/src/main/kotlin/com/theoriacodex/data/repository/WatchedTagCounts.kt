package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.normalizeMatchToken

const val WATCHED_TAGS_PER_SOURCE = 4_000
const val YEARLY_WATCHED_TAGS_PER_SOURCE = 500

internal fun LifetimeStatistics.recordWatchedTags(
    source: SourceKey,
    tags: Set<String>,
    limit: Int = WATCHED_TAGS_PER_SOURCE,
): LifetimeStatistics {
    val spellings = tags.mapNotNull { tag -> tag.trim().takeIf(String::isNotBlank) }
    if (spellings.isEmpty()) return this
    val counts = watchedByTag.toMutableMap()
    val rows = counts.mergeSpellings(source)
    val keys = spellings.groupBy(::normalizeMatchToken).map { (token, group) -> rows[token] ?: StatisticsTagKey(source, group.min()) }
    val (seen, unseen) = keys.partition(counts::containsKey)
    seen.forEach { key -> counts[key] = counts.getValue(key).saturatingAdd(1L) }
    var size = rows.size
    var floor = watchedTagFloors[source] ?: 0L
    for (key in unseen.sortedBy(StatisticsTagKey::tag)) {
        if (size >= limit) {
            floor = counts.entries.asSequence().filter { it.key.source == source }.minOf { it.value }
            val before = counts.size
            counts.entries.removeAll { (evicted, count) -> evicted.source == source && count == floor }
            size -= before - counts.size
        }
        counts[key] = floor.saturatingAdd(1L)
        size++
    }
    return copy(watchedByTag = counts, watchedTagFloors = if (floor > 0L) watchedTagFloors + (source to floor) else watchedTagFloors)
}

private fun MutableMap<StatisticsTagKey, Long>.mergeSpellings(source: SourceKey): Map<String, StatisticsTagKey> {
    val rows = HashMap<String, StatisticsTagKey>()
    val split = HashMap<String, MutableList<StatisticsTagKey>>()
    keys.forEach { key ->
        if (key.source != source) return@forEach
        val token = normalizeMatchToken(key.tag)
        rows.putIfAbsent(token, key)?.let { first -> split.getOrPut(token) { mutableListOf(first) } += key }
    }
    split.forEach { (token, group) ->
        val kept = group.minWith(compareByDescending<StatisticsTagKey> { getValue(it) }.thenBy(StatisticsTagKey::tag))
        val total = group.fold(0L) { sum, key -> sum.saturatingAdd(getValue(key)) }
        group.forEach { remove(it) }
        this[kept] = total
        rows[token] = kept
    }
    return rows
}

internal fun LifetimeStatistics.capWatchedTags(limit: Int = WATCHED_TAGS_PER_SOURCE): LifetimeStatistics {
    val sizes = HashMap<SourceKey, Int>()
    var stale = watchedTagFloors.values.any { it <= 0L }
    watchedByTag.forEach { (key, count) ->
        if (count < (watchedTagFloors[key.source] ?: 0L)) stale = true else sizes.merge(key.source, 1, Int::plus)
    }
    if (!stale && sizes.values.none { it > limit }) return this
    val floors = watchedTagFloors.filterValues { it > 0L }.toMutableMap()
    val kept = watchedByTag.filterTo(HashMap()) { (key, count) -> count >= (floors[key.source] ?: 0L) }
    sizes.filterValues { it > limit }.keys.forEach { source ->
        val dropped = kept.entries.filter { it.key.source == source }
            .sortedWith(compareByDescending<Map.Entry<StatisticsTagKey, Long>> { it.value }.thenBy { it.key.tag })
            .drop(limit)
        floors[source] = dropped.first().value
        dropped.forEach { kept.remove(it.key) }
    }
    return copy(watchedByTag = kept, watchedTagFloors = floors)
}

internal fun Map<StatisticsTagKey, Long>.mergeWatchedTags(
    other: Map<StatisticsTagKey, Long>,
    combine: (Long, Long) -> Long,
): Map<StatisticsTagKey, Long> {
    val left = collapseWatchedSpellings()
    val right = other.collapseWatchedSpellings()
    return (left.keys + right.keys).associate { identity ->
        val mine = left[identity]
        val theirs = right[identity]
        when {
            mine != null && theirs != null -> preferredWatchedKey(mine, theirs) to combine(mine.second, theirs.second)
            mine != null -> mine
            else -> requireNotNull(theirs)
        }
    }
}

private fun Map<StatisticsTagKey, Long>.collapseWatchedSpellings(): Map<Pair<SourceKey, String>, Pair<StatisticsTagKey, Long>> {
    val grouped = HashMap<Pair<SourceKey, String>, MutableList<Pair<StatisticsTagKey, Long>>>()
    forEach { (key, count) ->
        grouped.getOrPut(key.source to normalizeMatchToken(key.tag)) { mutableListOf() } += key to count
    }
    return grouped.mapValues { (_, entries) ->
        val kept = entries.minWith(compareByDescending<Pair<StatisticsTagKey, Long>> { it.second }.thenBy { it.first.tag }).first
        val total = entries.fold(0L) { sum, (_, count) -> sum.saturatingAdd(count) }
        kept to total
    }
}

private fun preferredWatchedKey(
    mine: Pair<StatisticsTagKey, Long>,
    theirs: Pair<StatisticsTagKey, Long>,
): StatisticsTagKey = if (mine.second > theirs.second || (mine.second == theirs.second && mine.first.tag <= theirs.first.tag)) {
    mine.first
} else {
    theirs.first
}
