package com.theoriacodex.app.resume

import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueItemTest {
    private val now = 100 * DAY
    private val source = SourceKey.parseOrThrow("custom_mihon_1")

    private fun gallery(id: String, pages: Int, viewed: Int, at: Long, unknownLength: Boolean = false) = RecentPostEntry(
        post = Post(
            id = PostId(source, id), preview = ImageRef("p", null, "image/jpeg"), full = null, mediaCount = pages, pageUrl = null, width = null, height = null,
            canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null, galleryLengthUnknown = unknownLength,
        ),
        viewedAtEpochMs = at, origin = ViewerStreamSource.SEARCH, originQueryHash = null, maxViewedMediaNumber = viewed,
    )

    private fun chapter(at: Long) = ResumableSeries(
        Series(SeriesId(source, "/s"), "S"), StoredSeriesEntry(SeriesEntry("/c/2", "Chapter 2"), 1, 0L), at,
    )

    private fun positions(vararg entries: RecentPostEntry) = entries.map { ReadingPosition(it.post.id, it.section, maxOf(it.maxViewedMediaNumber, 1), it.viewedAtEpochMs) }

    private fun positions(entries: List<RecentPostEntry>) = positions(*entries.toTypedArray())

    private fun search(at: Long) = RecentSearchEntry(emptySearchQuery(), "q$at", at)

    @Test
    fun `a gallery is in progress between its first and last page only (ADR 0248)`() {
        assertNull(continueItem(listOf(gallery("a", 10, 1, now - DAY)), positions(listOf(gallery("a", 10, 1, now - DAY))), null, null, emptyList(), now))
        assertNull(continueItem(listOf(gallery("a", 10, 10, now - DAY)), positions(listOf(gallery("a", 10, 10, now - DAY))), null, null, emptyList(), now))
        assertNull(continueItem(listOf(gallery("a", 2, 2, now - DAY)), positions(listOf(gallery("a", 2, 2, now - DAY))), null, null, emptyList(), now))
        assertNull(continueItem(listOf(gallery("a", 10, 5, now - DAY, unknownLength = true)), positions(listOf(gallery("a", 10, 5, now - DAY, unknownLength = true))), null, null, emptyList(), now))
        assertTrue(continueItem(listOf(gallery("a", 10, 5, now - DAY)), positions(listOf(gallery("a", 10, 5, now - DAY))), null, null, emptyList(), now) is ContinueItem.Gallery)
    }

    @Test
    fun `the newest activity wins and anything older than the window is gone (ADR 0248)`() {
        val old = gallery("old", 10, 5, now - 20 * DAY)
        val recent = gallery("recent", 10, 5, now - 3 * DAY)
        assertEquals(recent, (continueItem(listOf(old, recent), positions(old, recent), null, null, emptyList(), now) as ContinueItem.Gallery).entry)
        assertNull(continueItem(listOf(old), positions(old), null, null, emptyList(), now))
        val series = chapter(now - DAY)
        assertEquals(series, (continueItem(listOf(recent), positions(recent), series, null, emptyList(), now) as ContinueItem.Chapter).resumable)
        assertNull(continueItem(emptyList(), emptyList(), chapter(now - 15 * DAY), null, emptyList(), now))
    }

    @Test
    fun `a search stands only while nothing was opened after it (ADR 0248)`() {
        val opened = gallery("single", 1, 1, now - DAY)
        assertNull(continueItem(listOf(opened), positions(opened), null, null, listOf(search(now - 2 * DAY)), now))
        val kept = continueItem(listOf(opened), positions(opened), null, null, listOf(search(now - DAY / 2)), now)
        assertTrue(kept is ContinueItem.Search)
        assertNull(continueItem(emptyList(), emptyList(), null, null, listOf(search(now - 15 * DAY)), now))
    }

    @Test
    fun `a gallery's reading time, not its first view, ranks it and a gallery without a reading position never shows (ADR 0248)`() {
        val entry = gallery("a", 10, 5, now - 30 * DAY)
        val recentlyRead = listOf(ReadingPosition(entry.post.id, entry.section, 5, now - DAY))
        assertEquals(now - DAY, continueItem(listOf(entry), recentlyRead, null, null, emptyList(), now)?.atEpochMs)
        assertNull(continueItem(listOf(entry), emptyList(), null, null, emptyList(), now))
    }

    @Test
    fun `a chapter finished after a search supersedes it though the series is no longer resumable (ADR 0248)`() {
        assertNull(continueItem(emptyList(), emptyList(), null, now - DAY / 2, listOf(search(now - DAY)), now))
        assertTrue(continueItem(emptyList(), emptyList(), null, now - 2 * DAY, listOf(search(now - DAY)), now) is ContinueItem.Search)
    }

    @Test
    fun `nothing in progress is no item`() {
        assertNull(continueItem(emptyList(), emptyList(), null, null, emptyList(), now))
    }

    private companion object {
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
