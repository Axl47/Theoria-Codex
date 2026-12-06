package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterCopiesTest {
    @Test
    fun `other groups' copies of a chapter read as one chapter at the first copy's place, done once any copy is read (ADR 0253)`() {
        val entries = listOf(
            chapter("/4", 4f, "A", order = 0),
            chapter("/2b", 2f, "B", order = 1),
            chapter("/2a", 2f, "A", order = 2, read = true),
            chapter("/1", 1f, "A", order = 3),
        )

        val chapters = entries.readingChapters(manga())

        assertEquals(listOf(listOf("/1"), listOf("/2a", "/2b"), listOf("/4")), chapters.map { it.addresses })
        assertTrue(chapters[1].done)
        assertFalse("Stored read stays per row", entries.single { it.entry.address == "/2b" }.read)
    }

    @Test
    fun `a number repeated by one group, a copy with no group and an unlisted copy stay separate chapters (ADR 0253)`() {
        val restart = listOf(chapter("/s2c1", 1f, "A", order = 0), chapter("/s1c1", 1f, "A", order = 1))
        val blank = listOf(chapter("/1b", 1f, " ", order = 0), chapter("/1a", 1f, "A", order = 1))
        val unlisted = listOf(chapter("/1b", 1f, "B", order = -1), chapter("/1a", 1f, "A", order = 0))
        val partial = listOf(chapter("/1c", 1f, "A", order = 0), chapter("/1b", 1f, "B", order = 1), chapter("/1a", 1f, "A", order = 2))

        listOf(restart, blank, unlisted, partial).forEach { entries ->
            assertEquals(entries.size, entries.readingChapters(manga()).size)
        }
        assertEquals(1, listOf(chapter("/0b", -0f, "B", order = 0), chapter("/0a", 0f, "A", order = 1)).readingChapters(manga()).size)
    }

    @Test
    fun `a preferred group matches its own label first, then the same letters and digits, never through an empty key`() {
        val groups = listOf("Group A", "group-a", "***")

        assertEquals("Group A", groups.firstInGroup(" Group A ") { it })
        assertEquals("group-a", groups.drop(1).firstInGroup("GROUP A") { it })
        assertEquals(null, groups.take(2).firstInGroup("---") { it })
    }

    @Test
    fun `episodes never collapse`() {
        val anime = StoredSeries(Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/s"), "Series"))
        val entries = listOf(chapter("/1b", 1f, "B", order = 0), chapter("/1a", 1f, "A", order = 1))

        assertEquals(2, entries.readingChapters(anime).size)
    }

    @Test
    fun `the copy shown is the opened one, else a downloaded preferred, else a downloaded, else the preferred group's, else the opened chapter's group, else one with progress, else the first (ADR 0253)`() {
        val copies = listOf(
            chapter("/2c", 2f, "Gamma", order = 1, position = 3),
            chapter("/2b", 2f, "Beta", order = 2),
            chapter("/2a", 2f, "Alpha", order = 3),
        )
        val entries = copies + chapter("/1", 1f, "Beta", order = 4)
        fun shown(series: StoredSeries, anchor: String? = series.lastOpenedEntry, present: Set<String> = emptySet()) =
            entries.readingChapters(series, anchor, present).single { it.copies.size > 1 }.entry.entry.address

        assertEquals("/2c", shown(manga(preferred = "Alpha", lastOpened = "/2c"), present = setOf("/2a")))
        assertEquals("/2a", shown(manga(preferred = "alpha!"), present = setOf("/2b", "/2a")))
        assertEquals("/2b", shown(manga(preferred = "Alpha"), present = setOf("/2b")))
        assertEquals("/2a", shown(manga(preferred = " Alpha ")))
        assertEquals("/2b", shown(manga(lastOpened = "/1")))
        assertEquals("/2c", shown(manga()))
        val untouched = entries.map { it.copy(position = 0) }
        assertEquals("/2a", untouched.readingChapters(manga()).single { it.copies.size > 1 }.entry.entry.address)
    }

    @Test
    fun `a downloaded copy whose group matches the preferred one loosely beats another downloaded group (ADR 0253)`() {
        val copies = listOf(chapter("/3x", 3f, "Group A", order = 1), chapter("/3z", 3f, "group-a", order = 2), chapter("/3y", 3f, "C", order = 3))

        val shown = copies.readingChapters(manga(preferred = "Group A"), present = setOf("/3y", "/3z")).single().entry.entry.address

        assertEquals("/3z", shown)
    }

    @Test
    fun `every row lands in exactly one chapter, in reading order, and each chapter shows one of its copies`() {
        val random = Random(253)
        repeat(500) {
            val entries = List(random.nextInt(0, 12)) { index ->
                chapter(
                    "/$index",
                    number = if (random.nextInt(5) == 0) null else random.nextInt(1, 4).toFloat(),
                    group = listOf(null, "", "A", "B", "C").random(random),
                    order = random.nextInt(-1, 12),
                    read = random.nextBoolean(),
                )
            }
            val present = entries.filter { random.nextBoolean() }.map { it.entry.address }.toSet()

            val chapters = entries.readingChapters(manga(preferred = "B", lastOpened = entries.randomOrNull(random)?.entry?.address), present = present)

            val ordered = entries.inReadingOrder()
            assertEquals(ordered.size, chapters.sumOf { it.copies.size })
            assertEquals(ordered.toSet(), chapters.flatMap { it.copies }.toSet())
            assertEquals(chapters.map { it.copies.first() }, ordered.filter { row -> chapters.any { it.copies.first() == row } })
            assertTrue(chapters.all { it.entry in it.copies && it.done == it.copies.any(StoredSeriesEntry::read) })
        }
    }

    private fun manga(preferred: String? = null, lastOpened: String? = null) = StoredSeries(
        Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/s"), "Series"),
        lastOpenedEntry = lastOpened,
        preferredGroup = preferred,
    )

    private fun chapter(address: String, number: Float?, group: String?, order: Int, read: Boolean = false, position: Long = 0) =
        StoredSeriesEntry(SeriesEntry(address, address, number = number, translatorGroup = group), sourceOrder = order, firstSeenAtEpochMs = 1L, read = read, position = position)
}
