package com.theoriacodex.app.resume

import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class InProgressItemTest {
    private val now = 100 * DAY
    private val source = SourceKey.parseOrThrow("custom_mihon_1")

    private fun gallery(id: String, pages: Int, viewed: Int, unknownLength: Boolean = false) = RecentPostEntry(
        post = Post(
            id = PostId(source, id), preview = ImageRef("p", null, "image/jpeg"), full = null, mediaCount = pages, pageUrl = null, width = null, height = null,
            canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null, galleryLengthUnknown = unknownLength,
        ),
        viewedAtEpochMs = 0L, origin = ViewerStreamSource.SEARCH, originQueryHash = null, maxViewedMediaNumber = viewed,
    )

    private fun position(entry: RecentPostEntry, at: Long, page: Int = entry.maxViewedMediaNumber) =
        ReadingPosition(entry.post.id, entry.section, page, at)

    private fun chapter(at: Long, marker: String = "m") = InProgressItem.Chapter(
        ResumableSeries(StoredSeries(Series(SeriesId(source, "/s"), "S")), emptyList(), StoredSeriesEntry(SeriesEntry("/c/2", "Chapter 2"), 1, 0L), at), marker,
    )

    private fun ids(items: List<InProgressItem>) = items.map { (it as? InProgressItem.Gallery)?.entry?.post?.id?.sourcePostId ?: "series" }

    @Test
    fun `a gallery is in progress between its first and last page only (ADR 0248)`() {
        val entries = listOf(
            gallery("start", 10, 1), gallery("end", 10, 10), gallery("unknown", 10, 5, unknownLength = true), gallery("half", 10, 5),
        )
        assertEquals(listOf("half"), ids(inProgressItems(entries, entries.map { position(it, now) }, emptyList(), emptyMap(), now)))
        assertEquals(emptyList<String>(), ids(inProgressItems(entries, emptyList(), emptyList(), emptyMap(), now)))
    }

    @Test
    fun `items are ranked by reading time and leave after the window (ADR 0248)`() {
        val recent = gallery("recent", 10, 5)
        val old = gallery("old", 10, 5)
        val positions = listOf(position(recent, now - 3 * DAY), position(old, now - 15 * DAY))
        assertEquals(listOf("series", "recent"), ids(inProgressItems(listOf(old, recent), positions, listOf(chapter(now - DAY)), emptyMap(), now)))
    }

    @Test
    fun `a hidden item stays away until its saved place changes`() {
        val entry = gallery("a", 10, 5)
        val first = listOf(position(entry, now - DAY))
        val shown = inProgressItems(listOf(entry), first, listOf(chapter(now - DAY)), emptyMap(), now)
        val hidden = shown.associate { it.key to it.marker }
        val reopened = listOf(position(entry, now))
        assertEquals(emptyList<String>(), ids(inProgressItems(listOf(entry), reopened, listOf(chapter(now)), hidden, now)))
        val moved = listOf(position(entry, now, page = 4))
        assertEquals(listOf("a", "series"), ids(inProgressItems(listOf(entry), moved, listOf(chapter(now - 1, "next")), hidden, now)))
    }

    @Test
    fun `a series marker follows reading progress and not when it was read`() {
        fun entry(position: Long, at: Long?) = StoredSeriesEntry(SeriesEntry("/c/1", "One"), 0, 0L, position = position, lastReadAtEpochMs = at)
        val unread = StoredSeriesEntry(SeriesEntry("/c/2", "Two"), 1, 0L)
        assertEquals(seriesProgressMarker(listOf(entry(3, 1L))), seriesProgressMarker(listOf(entry(3, 9L), unread)))
        assertNotEquals(seriesProgressMarker(listOf(entry(3, 1L))), seriesProgressMarker(listOf(entry(4, 9L))))
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
