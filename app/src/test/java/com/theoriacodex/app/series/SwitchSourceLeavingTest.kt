package com.theoriacodex.app.series

import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.extensionSourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SwitchSourceLeavingTest {
    @get:Rule val folder = TemporaryFolder()
    private val from = Series(SeriesId(SeriesKind.MANGA.extensionSourceKey(1), "/old"), "Old")
    private val to = Series(SeriesId(SeriesKind.MANGA.extensionSourceKey(2), "/new"), "New")
    private val moves = mutableListOf<Pair<SeriesId, SeriesId>>()
    private val repository = object : SeriesRepository by StoredOnly(StoredSeries(from), emptyList()) {
        override suspend fun moveSeries(from: SeriesId, to: Series, entries: List<SeriesEntry>) = moves.add(from to to.id)
    }

    @Test fun `a switch under way finishes though its screen was left`() = runTest {
        val listing = CompletableDeferred<SeriesEntries>()
        val series = seriesDependencies(folder.root, repository, { emptyList() })
        val screen = launch { series.switchSource(from.id, source { listing.await() }, to) }
        runCurrent()

        screen.cancel()
        listing.complete(SeriesEntries(listOf(SeriesEntry("/new/1", "Chapter 1"))))
        advanceUntilIdle()

        assertEquals(listOf(from.id to to.id), moves)
    }

    @Test fun `a switch that fails reaches the screen that asked and nothing else`() {
        val error = assertThrows(IllegalStateException::class.java) {
            runTest { seriesDependencies(folder.root, repository, { emptyList() }).switchSource(from.id, source { error("Site down") }, to) }
        }
        assertEquals("Site down", error.message)
        assertEquals(emptyList<Any>(), moves)
    }

    private fun source(entries: suspend () -> SeriesEntries) =
        object : SeriesSource by FakeSeriesSource(to.id.source, { EntryMedia.Pages(emptyList()) }) {
            override suspend fun entries(series: Series, stored: List<SeriesEntry>) = entries()
        }
}
