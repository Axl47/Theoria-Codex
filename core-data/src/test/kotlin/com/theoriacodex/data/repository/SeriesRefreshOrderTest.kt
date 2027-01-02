package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesRefreshOrderTest {
    private val source = SourceKey.parseOrThrow("custom_mihon_1")
    private val stored = mutableListOf<Pair<String?, List<SeriesEntry>?>>()

    @Test fun `a series' details are stored before its chapters are asked for`() = runTest {
        val refreshing = Listing { stored.toList() }

        repository().refresh(refreshing, Series(SeriesId(source, "/1"), "Title"))

        assertEquals(listOf("Details" to null), refreshing.storedWhenAsked)
        assertEquals(listOf("/c1"), stored.last().second?.map(SeriesEntry::address))
    }

    @Test fun `a failed chapter list keeps the details that loaded`() = runTest {
        val refreshed = runCatching { repository().refresh(Listing { throw IOException("Lost") }, Series(SeriesId(source, "/1"), "Title")) }

        assertTrue(refreshed.isFailure)
        assertEquals(listOf<Pair<String?, List<SeriesEntry>?>>("Details" to null), stored)
    }

    @Test fun `a series whose last check failed waits behind one not tried since`() = runTest {
        val asked = mutableListOf<String>()
        val followed = listOf(
            facts("/failed", checkedAt = 1, attemptedAt = 50),
            facts("/waiting", checkedAt = 10, attemptedAt = 10),
            facts("/never", checkedAt = null, attemptedAt = null),
        )
        val repository = object : SeriesRepository by repository() {
            override suspend fun checkFacts() = followed
            override suspend fun series(id: SeriesId) = StoredSeries(Series(id, "Title"))
        }

        repository.checkFollowed({ Listing { series -> asked += series.id.address } }, runEvery = null, now = 100) { }

        assertEquals(listOf("/never", "/waiting", "/failed"), asked)
    }

    private fun facts(address: String, checkedAt: Long?, attemptedAt: Long?) =
        SeriesCheckFacts(SeriesId(source, address), "Title", checkedAt, attemptedAt, emptyList())

    private fun repository(): SeriesRepository = object : SeriesRepository by StoredSeriesFake(emptyList(), emptyList()) {
        override suspend fun store(series: Series, entries: List<SeriesEntry>?): List<SeriesEntry> {
            stored += series.description to entries
            return emptyList()
        }
    }

    private inner class Listing(private val onEntries: (Series) -> Any?) : SeriesSource by MediaSource(source, { EntryMedia.Pages(emptyList()) }) {
        var storedWhenAsked: Any? = null
        override suspend fun details(series: Series) = series.copy(description = "Details")
        override suspend fun entries(series: Series, stored: List<SeriesEntry>): SeriesEntries {
            storedWhenAsked = onEntries(series)
            return SeriesEntries(listOf(SeriesEntry("/c1", "Chapter 1")))
        }
    }
}
