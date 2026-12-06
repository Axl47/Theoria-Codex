package com.theoriacodex.app.series

import com.theoriacodex.data.repository.ChapterDownload
import com.theoriacodex.data.repository.ReadingChapter
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.inReadingOrder
import com.theoriacodex.data.repository.matchKey
import com.theoriacodex.data.repository.readingChapters
import com.theoriacodex.domain.series.SeriesKind

class ChapterPositions(
    private val chapters: List<ReadingChapter> = emptyList(),
    val grouped: Boolean = false,
) {
    private val positions: Map<String, Int> = buildMap {
        chapters.forEachIndexed { position, chapter -> chapter.addresses.forEach { put(it, position) } }
    }
    private val firstUnread = chapters.indexOfFirst { !it.done }

    fun shown(entries: List<StoredSeriesEntry>): List<StoredSeriesEntry> {
        val representatives = chapters.mapTo(HashSet()) { it.entry.entry.address }
        return entries.filter { !grouped || it.entry.address in representatives }.map { if (done(it) && !it.read) it.copy(read = true) else it }
    }

    fun newestFirst(entry: StoredSeriesEntry): Int = positions[entry.entry.address]?.let { chapters.lastIndex - it } ?: entry.sourceOrder

    fun done(entry: StoredSeriesEntry): Boolean = positions[entry.entry.address]?.let { chapters[it].done } ?: entry.read

    fun hasPreviousUnread(address: String): Boolean = positions[address]?.let { firstUnread in 0 until it } == true

    fun previousUnread(address: String): List<ReadingChapter> =
        positions[address]?.let { position -> chapters.take(position).filter { !it.done } }.orEmpty()

    fun copiesOf(address: String): List<String> = positions[address]?.let { chapters[it].addresses } ?: listOf(address)
}

internal fun chapterPositions(stored: StoredSeries?, entries: List<StoredSeriesEntry>, downloads: Map<String, ChapterDownload>): ChapterPositions =
    if (stored == null) {
        ChapterPositions(entries.inReadingOrder().map { ReadingChapter(it) })
    } else {
        ChapterPositions(entries.readingChapters(stored, anchor = null, present = downloads.onDevice()), grouped = stored.preferredGroup != null)
    }

internal fun Map<String, ChapterDownload>.onDevice(): Set<String> = filterValues { it == ChapterDownload.OnDevice }.keys

internal class GroupChoices(
    val groups: List<String>,
    val selected: String?,
    val all: Boolean,
    val onSelect: (String?) -> Unit,
)

internal fun SeriesPageState.groupChoices(onSelect: (String?) -> Unit): GroupChoices? {
    val stored = stored?.takeIf { kind == SeriesKind.MANGA } ?: return null
    val groups = entries.filter { it.sourceOrder >= 0 }.inReadingOrder()
        .mapNotNull { it.entry.translatorGroup?.trim()?.takeIf(String::isNotEmpty) }.distinct()
    val preferred = stored.preferredGroup?.trim()
    if (groups.size < 2 && preferred == null) return null
    val selected = preferred?.let { wanted -> groups.firstOrNull { it == wanted } ?: groups.firstOrNull { matchKey(it) == matchKey(wanted) } }
    return GroupChoices(groups, selected, all = preferred == null, onSelect)
}
