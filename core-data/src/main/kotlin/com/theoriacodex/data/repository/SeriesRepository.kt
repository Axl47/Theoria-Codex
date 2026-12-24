package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

data class StoredSeries(
    val series: Series,
    val followed: Boolean = false,
    val readingMode: GalleryReadingMode? = null,
    val lastOpenedEntry: String? = null,
    val downloadNewChapters: Boolean = false,
    val chaptersShareFirstPage: Boolean = false,
    val followedAtEpochMs: Long? = null,
    val checkedAtEpochMs: Long? = null,
    val preferredGroup: String? = null,
    val pageLayout: PageLayout? = null,
    val attemptedAtEpochMs: Long? = null,
)

const val SERIES_ENTRY_MOVED_ORDER = -2

data class StoredSeriesEntry(
    val entry: SeriesEntry,
    val sourceOrder: Int,
    val firstSeenAtEpochMs: Long,
    val read: Boolean = false,
    val position: Long = 0,
    val length: Long? = null,
    val lastReadAtEpochMs: Long? = null,
    val pageFraction: PageFraction? = null,
) {
    val moved: Boolean get() = sourceOrder == SERIES_ENTRY_MOVED_ORDER

    val hasProgress: Boolean get() = !moved && (read || position > 0)

    val pageOffset: Float? get() = pageFraction?.takeIf { it.page == position && position > 0 }?.fraction
}

data class Release(val number: Float, val translatorGroup: String?, val season: String?)

val SeriesEntry.release: Release? get() = number?.let { Release(it, translatorGroup, season) }

data class PageFraction(val page: Long, val fraction: Float) {
    companion object {
        fun of(page: Long, fraction: Float?): PageFraction? = fraction?.takeIf { it.isFinite() }?.let { PageFraction(page, it.coerceIn(0f, 1f)) }
    }
}

data class FollowedSeries(
    val series: Series,
    val unreadCount: Int,
    val followedAtEpochMs: Long? = null,
    val lastReadAtEpochMs: Long? = null,
    val lastUpdatedAtEpochMs: Long? = null,
    val started: Boolean = false,
    val entryCount: Int = 0,
)

data class ResumableSeries(
    val stored: StoredSeries,
    val entries: List<StoredSeriesEntry>,
    val entry: StoredSeriesEntry,
    val lastReadAtEpochMs: Long,
) {
    val series get() = stored.series
}

data class EntryProgressRestore(
    val entries: List<StoredSeriesEntry> = emptyList(),
    val restoreLastOpened: Boolean = false,
    val lastOpenedEntry: String? = null,
) {
    val isEmpty: Boolean get() = entries.isEmpty() && !restoreLastOpened
}

data class SeriesYearActivity(
    val series: StoredSeries,
    val readEntriesInYear: List<StoredSeriesEntry>,
)

interface SeriesRepository {
    fun observeFollowed(): Flow<List<FollowedSeries>>

    fun observeHasFollowed(): Flow<Boolean> = observeFollowed().map { it.isNotEmpty() }.distinctUntilChanged()

    fun observeFollowedIds(): Flow<List<SeriesId>> = observeFollowed().map { followed -> followed.map { it.series.id } }.distinctUntilChanged()

    fun observeCheckInputs(): Flow<List<SeriesCheckInput>> = observeFollowed().map { followed ->
        followed.map { checkFactsOf(it.series, stored = null).unitInput() }
    }

    suspend fun checkFacts(): List<SeriesCheckFacts> = observeFollowed().first().map { checkFactsOf(it.series, series(it.series.id)) }

    suspend fun recordCheckAttempt(id: SeriesId, at: Long) = Unit

    fun observeResumableSeries(since: Long = Long.MIN_VALUE): Flow<List<ResumableSeries>> = flowOf(emptyList())

    fun observeSeries(id: SeriesId): Flow<StoredSeries?>

    fun observeEntries(id: SeriesId): Flow<List<StoredSeriesEntry>>

    suspend fun series(id: SeriesId): StoredSeries?

    suspend fun entries(id: SeriesId): List<StoredSeriesEntry>

    suspend fun storedEntries(id: SeriesId): List<StoredSeriesEntry> = entries(id)

    suspend fun listedEntry(id: SeriesId, address: String): StoredSeriesEntry? = entries(id).firstOrNull { it.entry.address == address }

    suspend fun storedEntry(id: SeriesId, address: String): StoredSeriesEntry? = listedEntry(id, address)

    suspend fun store(series: Series, entries: List<SeriesEntry>? = null): List<SeriesEntry>

    suspend fun storeIfAbsent(series: Series): Boolean {
        if (series(series.id) != null) return false
        store(series)
        return true
    }

    suspend fun hasAnyProgress(id: SeriesId): Boolean =
        series(id)?.lastOpenedEntry != null || entries(id).any { it.hasProgress }

    suspend fun storeEntries(id: SeriesId, entries: List<SeriesEntry>, seriesMemo: String? = null): List<SeriesEntry>

    suspend fun setFollowed(id: SeriesId, followed: Boolean)

    suspend fun setReadingMode(id: SeriesId, mode: GalleryReadingMode)

    suspend fun setPageLayout(id: SeriesId, layout: PageLayout)

    suspend fun setDownloadNewChapters(id: SeriesId, on: Boolean)

    suspend fun setPreferredGroup(id: SeriesId, group: String?)

    suspend fun setChaptersShareFirstPage(id: SeriesId)

    suspend fun setAllRead(id: SeriesId, read: Boolean): EntryProgressRestore

    suspend fun setEntriesRead(id: SeriesId, entryAddresses: List<String>, read: Boolean): EntryProgressRestore

    suspend fun restoreProgress(id: SeriesId, restore: EntryProgressRestore)

    suspend fun recordProgress(id: SeriesId, entryAddress: String, position: Long, length: Long?, pageOffset: Float? = null)

    suspend fun moveSeries(from: SeriesId, to: Series, entries: List<SeriesEntry>): Boolean

    suspend fun seriesActivityInRange(startEpochMs: Long, endEpochMs: Long): List<SeriesYearActivity> = emptyList()

    fun observeReadActivityTimestamps(): Flow<List<Long>> = flowOf(emptyList())
}

fun StoredSeriesEntry.withProgress(position: Long, length: Long, kind: SeriesKind, pageOffset: Float? = null): StoredSeriesEntry = when (kind) {
    SeriesKind.MANGA -> {
        val reached = position.coerceIn(1, length.coerceAtLeast(1))
        val fraction = PageFraction.of(reached, pageOffset?.takeIf { it.isFinite() } ?: this.pageOffset.takeIf { reached == this.position })
        copy(position = reached, length = length, read = read || reached >= length, pageFraction = fraction)
    }
    SeriesKind.ANIME -> if (length <= 0) this else {
        val reached = position.coerceIn(0, length)
        copy(position = reached, length = length, read = read || reached * 100 >= length * ANIME_FINISHED_PERCENT)
    }
}

const val ANIME_FINISHED_PERCENT = 85

fun List<StoredSeriesEntry>.inReadingOrder(): List<StoredSeriesEntry> = sortedByDescending { it.sourceOrder }

fun continueEntry(series: StoredSeries, entries: List<StoredSeriesEntry>, present: Set<String> = emptySet()): StoredSeriesEntry? =
    continueChapter(series, entries, present)?.entry

fun continueChapter(series: StoredSeries, entries: List<StoredSeriesEntry>, present: Set<String> = emptySet()): ReadingChapter? {
    val ordered = entries.readingChapters(series, present = present)
    val started = if (series.series.id.source.seriesKind == SeriesKind.ANIME) 0L else 1L
    val opened = ordered.indexOfFirst { it.entry.entry.address == series.lastOpenedEntry }
    val lastOpened = ordered.getOrNull(opened)
    return lastOpened?.takeIf { !it.done }
        ?: lastOpened?.let { ordered.getOrNull(opened + 1) }?.let { next -> next.partway(started) ?: next.takeIf { !it.done } }
        ?: ordered.asReversed().firstNotNullOfOrNull { it.partway(started) }
        ?: ordered.firstOrNull { !it.done }
        ?: lastOpened
        ?: ordered.lastOrNull()
}

private fun ReadingChapter.partway(started: Long): ReadingChapter? = when {
    done -> null
    entry.position > started -> this
    else -> copies.filter { it.position > started }.maxByOrNull { it.lastReadAtEpochMs ?: 0L }?.let { copy(entry = it) }
}

fun StoredSeriesEntry.resumePageIndex(): Int = if (read) 0 else (position - 1).coerceAtLeast(0).toInt()

fun StoredSeriesEntry.resumePageOffset(): Float? = if (read) null else pageOffset

fun StoredSeriesEntry.resumePositionMs(): Long {
    val length = length ?: return position
    return if (episodeStartsOver(position, length)) 0 else position
}

fun episodeStartsOver(positionMs: Long, lengthMs: Long): Boolean =
    lengthMs > 0 && positionMs >= lengthMs - minOf(RESUME_TAIL_MS, lengthMs / 10)

const val RESUME_TAIL_MS = 120_000L
