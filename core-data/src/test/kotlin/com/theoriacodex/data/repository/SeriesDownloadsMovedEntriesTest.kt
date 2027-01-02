package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeriesDownloadsMovedEntriesTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = EpisodeDownloadHarness.SERIES
    private val before = listOf(row("/p1", order = 0), row("/other", order = 1, number = 2f))
    private val after = listOf(row("/p1", order = SERIES_ENTRY_MOVED_ORDER), row("/new", order = 0), row("/other", order = 1, number = 2f))
    private val listed = MutableStateFlow(before)
    private val repository = object : SeriesRepository by StoredSeriesFake(listOf(StoredSeries(Series(id, "Title"))), emptyList()) {
        override suspend fun entries(id: SeriesId) = listed.value.filterNot { it.moved }
        override suspend fun storedEntries(id: SeriesId) = listed.value
        override suspend fun listedEntry(id: SeriesId, address: String) = entries(id).firstOrNull { it.entry.address == address }
        override suspend fun storedEntry(id: SeriesId, address: String) = storedEntries(id).firstOrNull { it.entry.address == address }
        override fun observeEntries(id: SeriesId): Flow<List<StoredSeriesEntry>> = MutableStateFlow(listed.value.filterNot { it.moved })
    }

    @Test fun `a download stays with its chapter when the source gives the chapter a new address`() = runTest {
        val downloads = downloaded().downloads
        listed.value = after

        assertEquals(setOf("/new"), downloads.downloaded(id))
        assertEquals(setOf("/new"), downloads.onDevice(id).first { it != setOf("/p1") })
        assertEquals(setOf("/new"), downloads.leadPages(id).first { "/p1" !in it }.keys)
        assertNotNull(downloads.chapter(id, "/new"))
        assertNotNull(downloads.chapter(id, "/p1"))
    }

    @Test fun `deleting a chapter by its new address deletes the copy saved under the old one`() = runTest {
        val harness = downloaded()
        listed.value = after

        harness.downloads.delete(id, setOf("/new"))

        assertEquals(emptySet<String>(), harness.downloads.downloaded(id))
        assertEquals(null, harness.store.find(PostId(id.source, "/p1")))
    }

    @Test fun `a chapter held for later lets the rest of the queue go first`() = runTest {
        val harness = harness().also { it.streams = { throw IOException("Lost") } }
        harness.downloads.download(id, listOf("/other", "/p1"))

        harness.downloads.drain(automatic = false)

        assertEquals(listOf("/p1", "/other"), queued())
    }

    private suspend fun TestScope.downloaded(): EpisodeDownloadHarness = harness().also {
        it.downloads.download(id, listOf("/p1"))
        assertEquals(DrainResult(downloaded = 1), it.downloads.drain(automatic = false))
        val saved: Post? = it.store.find(PostId(id.source, "/p1"))
        assertNotNull(saved)
    }

    private fun TestScope.harness() = EpisodeDownloadHarness(folder.root, before, this, FakeSeriesTransport(), repository = repository)

    private fun queued(): List<String> = Regex("\"entry\":\\s*\"([^\"]+)\"").findAll(folder.root.resolve("queue.json").readText()).map { it.groupValues[1] }.toList()

    private fun row(address: String, order: Int, number: Float = 1f) =
        StoredSeriesEntry(SeriesEntry(address, "Episode ${number.toInt()}", number), order, firstSeenAtEpochMs = 0)
}
