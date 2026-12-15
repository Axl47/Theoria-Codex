package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterArrivalsTest {
    private val manga = StoredSeries(Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/m"), "Manga"))
    private val anime = StoredSeries(Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/a"), "Anime"))
    private val four = copy("A", number = 4f)
    private val a = copy("A")
    private val b = copy("B")

    private fun copy(group: String?, number: Float = 5f, address: String = "/c/$number-$group") = SeriesEntry(address, "Chapter $number", number, group)

    private fun stored(entry: SeriesEntry, at: Long) = StoredSeriesEntry(entry, sourceOrder = 0, firstSeenAtEpochMs = at)

    private fun delisted(entry: SeriesEntry, at: Long) = StoredSeriesEntry(entry, sourceOrder = -1, firstSeenAtEpochMs = at)

    private fun known(vararg rows: StoredSeriesEntry) = rows.associateBy { it.entry.address }

    @Test
    fun `a new copy of a chapter the device knows takes that chapter's earliest stamp and is not new (ADR 0291)`() {
        val c = copy("C")
        val beside = chapterArrivals(manga, listOf(a, b, c, four), known(stored(a, 300), stored(c, 100), stored(four, 50)), emptyList())
        val moved = copy("A", address = "/moved/5-A")
        val afterMove = chapterArrivals(manga, listOf(moved, b, four), known(stored(a, 100).copy(entry = moved), stored(b, 200), stored(four, 50)), emptyList())

        assertEquals(ChapterArrivals(mapOf(b.address to 100L), emptyList()), beside)
        assertEquals(ChapterArrivals(emptyMap(), emptyList()), afterMove)
    }

    @Test
    fun `a chapter arriving as several groups' copies at once is new once, as the preferred group's copy or else the first listed (ADR 0291)`() {
        val listing = listOf(a, b, four)
        val before = known(stored(four, 50))

        assertEquals(ChapterArrivals(emptyMap(), listOf(listOf(a, b))), chapterArrivals(manga, listing, before, emptyList()))
        assertEquals(ChapterArrivals(emptyMap(), listOf(listOf(b, a))), chapterArrivals(manga.copy(preferredGroup = " B "), listing, before, emptyList()))
    }

    @Test
    fun `a delisted copy still makes its chapter known, and the old address of a listed release is not counted twice (ADR 0291)`() {
        val swapped = chapterArrivals(manga, listOf(b, four), known(stored(four, 50)), listOf(delisted(a, 300), delisted(copy("A", address = "/old/5-A"), 100)))
        val oldAddress = chapterArrivals(manga, listOf(a, b, four), known(stored(a, 300), stored(four, 50)), listOf(delisted(copy("A", address = "/old/5-A"), 100)))

        assertEquals(ChapterArrivals(mapOf(b.address to 100L), emptyList()), swapped)
        assertEquals(ChapterArrivals(mapOf(b.address to 300L), emptyList()), oldAddress)
    }

    @Test
    fun `a number one group repeats, a row with no group and an episode each arrive on their own (ADR 0291)`() {
        val restart = copy("A", address = "/v2/5-A")
        val ungrouped = copy(null, address = "/c/5")
        val before = known(stored(a, 100))

        assertEquals(listOf(listOf(restart), listOf(b)), chapterArrivals(manga, listOf(restart, b, a), before, emptyList()).chapters)
        assertEquals(listOf(listOf(ungrouped)), chapterArrivals(manga, listOf(ungrouped, a), before, emptyList()).chapters)
        assertEquals(ChapterArrivals(emptyMap(), listOf(listOf(b))), chapterArrivals(anime, listOf(b, a), before, emptyList()))
    }

    @Test
    fun `a chapter's notice follows its earliest known copy's arrival and reading, dropped or not, and names a listed copy (ADR 0291)`() {
        val rows = listOf(stored(b, 200), stored(four, 50), delisted(a, 100))
        val readInDropped = rows.map { if (it.entry == a) it.copy(read = true) else it }

        assertEquals(listOf(b), rows.unreadChapterArrivals(manga, 51L..100L))
        assertEquals(emptyList<SeriesEntry>(), rows.unreadChapterArrivals(manga, 101L..200L))
        assertEquals(emptyList<SeriesEntry>(), readInDropped.unreadChapterArrivals(manga, 51L..200L))
    }
}
