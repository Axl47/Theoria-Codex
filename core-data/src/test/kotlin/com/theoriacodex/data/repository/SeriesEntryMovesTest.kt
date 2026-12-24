package com.theoriacodex.data.repository

import com.theoriacodex.domain.series.SeriesEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class SeriesEntryMovesTest {
    @Test
    fun `a moved episode never answers as another season's, even once its own season is dropped (ADR 0256)`() {
        fun row(address: String, number: Float, order: Int, season: String? = null) =
            StoredSeriesEntry(SeriesEntry(address, "Episode", number, season = season), sourceOrder = order, firstSeenAtEpochMs = 0)
        val moved = row("/e1", 1f, SERIES_ENTRY_MOVED_ORDER)
        for (episode in listOf("/x1", "/e1")) {
            val first = row("/s1\n$episode", 1f, 0, "Season 1")
            val second = row("/s2\n$episode", 1f, 0, "Season 2")
            assertEquals(first, listOf(moved, first).progressHolders()["/e1"])
            assertEquals(moved, listOf(moved, first.copy(sourceOrder = -1), second).progressHolders()["/e1"])
        }
    }

    private fun shown(entry: SeriesEntry) = StoredSeriesEntry(entry, sourceOrder = 0, firstSeenAtEpochMs = 0)

    @Test
    fun `numbers repeated across the new seasons pair nothing, even beside a season that kept its addresses (ADR 0015, 0256)`() {
        val flat = (1..3).map { shown(SeriesEntry("/e$it", "Episode $it", it.toFloat())) }
        val kept = (1..2).map { SeriesEntry("/s1\n/e$it", "Episode $it", it.toFloat(), season = "Season 1") }
        val renumbered = (1..3).map { SeriesEntry("/s2\n/x$it", "Episode $it", it.toFloat(), season = "Season 2") }

        assertEquals(
            mapOf("/s1\n/e1" to flat[0], "/s1\n/e2" to flat[1]),
            movedEntries(emptyList(), kept + renumbered, flat),
        )
    }

    @Test
    fun `a seasonal episode stored without its label pairs with a flat one by address, not by number (ADR 0015, 0256)`() {
        val restored = shown(SeriesEntry("/s2\n/e10", "Episode 1", 1f))
        val flat = listOf(SeriesEntry("/e1", "Episode 1", 1f), SeriesEntry("/e10", "Episode 13", 13f))

        assertEquals(mapOf("/e10" to restored), movedEntries(emptyList(), flat, listOf(restored)))
    }
}
