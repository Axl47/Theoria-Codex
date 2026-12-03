package com.theoriacodex.app.series

import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedEntryTest {
    private val entries = listOf(
        stored("/c/3", 3f, order = 0),
        stored("/c/2-alt", 2f, order = 1),
        stored("/c/2", 2f, order = 2),
        stored("/c/1", 1f, order = 3),
    )

    @Test
    fun `an exact address wins over a number match`() {
        assertEquals("/c/1", matchSharedEntry(entries, SharedEntryFocus(entryAddress = "/c/1", entryNumber = 3f))?.entry?.address)
    }

    @Test
    fun `an unknown address falls back to a number only one entry carries`() {
        assertEquals("/c/3", matchSharedEntry(entries, SharedEntryFocus(entryAddress = "/gone", entryNumber = 3f))?.entry?.address)
        assertNull(matchSharedEntry(entries, SharedEntryFocus(entryAddress = "/gone", entryNumber = 2f)))
        assertNull(matchSharedEntry(entries.reversed(), SharedEntryFocus(entryNumber = 2f)))
    }

    @Test
    fun `negative, NaN, or unmatched numbers find nothing`() {
        assertNull(matchSharedEntry(entries, SharedEntryFocus(entryNumber = -1f)))
        assertNull(matchSharedEntry(entries, SharedEntryFocus(entryNumber = Float.NaN)))
        assertNull(matchSharedEntry(entries, SharedEntryFocus(entryNumber = 9f)))
        assertNull(matchSharedEntry(entries, SharedEntryFocus(entryAddress = "/gone")))
    }

    @Test
    fun `the spot names a manga page or an anime timestamp, and nothing otherwise`() {
        assertEquals("Shared · Page 4", sharedLabel(SeriesKind.MANGA, SharedEntryFocus(entryNumber = 1f, page = 4)))
        assertEquals("Shared · 14:22", sharedLabel(SeriesKind.ANIME, SharedEntryFocus(entryNumber = 1f, positionSeconds = 862)))
        assertEquals("Shared", sharedLabel(SeriesKind.MANGA, SharedEntryFocus(entryNumber = 1f, page = 0, positionSeconds = 862)))
        assertNull(formatSharedSpot(SeriesKind.ANIME, SharedEntryFocus(page = 4, positionSeconds = 0)))
    }

    private fun stored(address: String, number: Float, order: Int) =
        StoredSeriesEntry(SeriesEntry(address, "Chapter $number", number = number), sourceOrder = order, firstSeenAtEpochMs = 1L)
}
