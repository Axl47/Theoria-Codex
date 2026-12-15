package com.theoriacodex.app.resume

import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.SourceKey

sealed interface InProgressItem {
    val source: SourceKey
    val atEpochMs: Long
    val key: String
    val marker: String

    data class Gallery(val entry: RecentPostEntry, val mediaNumber: Int, override val atEpochMs: Long) : InProgressItem {
        override val source get() = entry.post.id.source
        override val key get() = "gallery:${entry.section}:${source.id}:${entry.post.id.sourcePostId}"
        override val marker get() = "$mediaNumber:${entry.maxViewedMediaNumber}"
        val pageCount get() = entry.post.mediaCount ?: entry.post.media.size
    }

    data class Chapter(val resumable: ResumableSeries, override val marker: String) : InProgressItem {
        override val source get() = resumable.series.id.source
        override val atEpochMs get() = resumable.lastReadAtEpochMs
        override val key get() = "series:${source.id}:${resumable.series.id.address}"
    }
}

const val IN_PROGRESS_WINDOW_MS = 14 * 24 * 60 * 60 * 1000L

fun inProgressItems(
    watched: List<RecentPostEntry>,
    positions: List<ReadingPosition>,
    chapters: List<InProgressItem.Chapter>,
    hidden: Map<String, String>,
    nowEpochMs: Long,
): List<InProgressItem> {
    val saved = positions.associateBy { it.postId to it.section }
    val galleries = watched.mapNotNull { entry ->
        saved[entry.post.id to entry.section]?.let { InProgressItem.Gallery(entry, it.mediaNumber, it.lastViewedAt) }
    }.filter { !it.entry.post.galleryLengthUnknown && it.entry.maxViewedMediaNumber in 2 until it.pageCount }
    return (galleries + chapters)
        .filter { it.atEpochMs >= nowEpochMs - IN_PROGRESS_WINDOW_MS && hidden[it.key] != it.marker }
        .sortedByDescending { it.atEpochMs }
}

fun seriesProgressMarker(entries: List<StoredSeriesEntry>): String =
    entries.filter { it.lastReadAtEpochMs != null }.maxByOrNull { it.lastReadAtEpochMs ?: 0L }
        ?.let { "${it.entry.address}:${it.position}:${it.read}" }.orEmpty()
