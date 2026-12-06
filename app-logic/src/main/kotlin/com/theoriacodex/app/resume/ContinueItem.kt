package com.theoriacodex.app.resume

import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.domain.model.Post

sealed interface ContinueItem {
    val atEpochMs: Long

    data class Gallery(val entry: RecentPostEntry, override val atEpochMs: Long) : ContinueItem

    data class Chapter(val resumable: ResumableSeries) : ContinueItem {
        override val atEpochMs: Long get() = resumable.lastReadAtEpochMs
    }

    data class Search(val entry: RecentSearchEntry) : ContinueItem {
        override val atEpochMs: Long get() = entry.searchedAtEpochMs
    }
}

const val CONTINUE_WINDOW_MS = 14 * 24 * 60 * 60 * 1000L

fun continueItem(
    watched: List<RecentPostEntry>,
    positions: List<ReadingPosition>,
    series: ResumableSeries?,
    lastSeriesReadAtEpochMs: Long?,
    searches: List<RecentSearchEntry>,
    nowEpochMs: Long,
): ContinueItem? {
    val since = nowEpochMs - CONTINUE_WINDOW_MS
    val lastViewed = positions.associate { (it.postId to it.section) to it.lastViewedAt }
    val galleries = watched.filter { it.inProgress() }.mapNotNull { entry ->
        lastViewed[entry.post.id to entry.section]?.let { at -> ContinueItem.Gallery(entry, at) }
    }
    val newestWatched = maxOf(watched.maxOfOrNull(RecentPostEntry::viewedAtEpochMs) ?: Long.MIN_VALUE, lastSeriesReadAtEpochMs ?: Long.MIN_VALUE)
    val search = searches.filterNot { it.isRetiredForYouSearch || it.searchedAtEpochMs < newestWatched }
        .maxByOrNull(RecentSearchEntry::searchedAtEpochMs)?.let(ContinueItem::Search)
    return (galleries + listOfNotNull(series?.let(ContinueItem::Chapter), search))
        .filter { it.atEpochMs >= since }
        .maxByOrNull(ContinueItem::atEpochMs)
}

private fun RecentPostEntry.inProgress(): Boolean {
    if (post.galleryLengthUnknown) return false
    val pages = post.pageCount()
    return maxViewedMediaNumber > 1 && maxViewedMediaNumber < pages
}

private fun Post.pageCount(): Int = mediaCount ?: media.size
