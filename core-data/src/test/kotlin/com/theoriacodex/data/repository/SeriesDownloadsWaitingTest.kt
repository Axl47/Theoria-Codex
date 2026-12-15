package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesDownloadsWaitingTest {
    @get:Rule val folder = TemporaryFolder()

    private val id = EpisodeDownloadHarness.SERIES
    private val elsewhere = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_8"), "/anime/2")
    private val stored = listOf(id, elsewhere).map { StoredSeries(Series(it, "Title")) }
    private val entries = listOf("/p1", "/p2").mapIndexed { order, address -> StoredSeriesEntry(SeriesEntry(address, address), order, firstSeenAtEpochMs = 0) }
    private val sourcesChanged = MutableStateFlow(0)
    private val seen = mutableListOf<Map<Boolean, List<String>>>()

    @Test fun `a chapter waits while its source is off, with no drain running, until the source is on or the chapter is cancelled (ADR 0292)`() = runTest {
        val harness = harness(off = setOf(id.source))
        harness.downloads.download(id, listOf("/e1"))
        follow(harness)
        assertEquals(listOf(mapOf(false to listOf("/e1"))), seen)

        harness.off = emptySet()
        sourcesChanged.value++
        runCurrent()
        assertEquals(emptyMap<Boolean, List<String>>(), seen.last())

        harness.off = setOf(id.source)
        sourcesChanged.value++
        runCurrent()
        assertEquals(mapOf(false to listOf("/e1")), seen.last())
        harness.downloads.delete(id, "/e1")
        runCurrent()
        assertEquals(emptyMap<Boolean, List<String>>(), seen.last())
    }

    @Test fun `turning one lane's source on clears only that lane (ADR 0292)`() = runTest {
        val harness = harness(off = setOf(id.source, elsewhere.source))
        harness.downloads.download(id, listOf("/e1"))
        harness.downloads.download(elsewhere, listOf("/e2"), automatic = true)
        follow(harness)
        assertEquals(mapOf(false to listOf("/e1"), true to listOf("/e2")), seen.last())

        harness.off = setOf(elsewhere.source)
        sourcesChanged.value++
        runCurrent()
        assertEquals(mapOf(true to listOf("/e2")), seen.last())
    }

    @Test fun `an empty queue looks up no source (ADR 0292)`() = runTest {
        val harness = harness(off = setOf(id.source))
        follow(harness)
        sourcesChanged.value++
        runCurrent()

        assertEquals(listOf(emptyMap<Boolean, List<String>>()), seen)
        assertEquals(0, harness.sourceLookups)
    }

    @Test fun `a source whose lookup fails is not off, as a drain holds its chapters for later (ADR 0292)`() = runTest {
        val harness = harness()
        harness.onLookup = { throw IOException("Packages cannot be read") }
        harness.downloads.download(id, listOf("/p1"))
        follow(harness)
        assertEquals(listOf(emptyMap<Boolean, List<String>>()), seen)
        assertEquals(DrainResult(downloaded = 0, retry = true), harness.downloads.drain(automatic = false))

        harness.onLookup = {}
        harness.off = setOf(id.source)
        sourcesChanged.value++
        runCurrent()
        assertEquals(mapOf(false to listOf("/p1")), seen.last())
    }

    @Test fun `a drain stopped by a storage failure keeps the chapters it found unavailable and says what stopped it (ADR 0292)`() = runTest {
        val broken = IOException("Disk error")
        val repository = object : SeriesRepository by StoredSeriesFake(stored, entries) {
            override suspend fun storedEntry(id: SeriesId, address: String) = if (address == "/p2") throw broken else null
        }
        val harness = EpisodeDownloadHarness(folder.root, entries, this, FakeSeriesTransport(), stored, repository)
        harness.downloads.download(id, listOf("/gone", "/p2"))

        val result = harness.downloads.drain(automatic = false)

        assertEquals(DrainResult(downloaded = 0, failed = listOf(ChapterName(id, "Title", "")), stopped = broken), result)
        assertEquals(setOf("/p2"), EpisodeDownloadHarness(folder.root, entries, this, FakeSeriesTransport(), stored).queued(id))
    }

    private fun TestScope.harness(off: Set<SourceKey> = emptySet()) =
        EpisodeDownloadHarness(folder.root, entries, this, FakeSeriesTransport(), stored).also { it.off = off }

    private fun TestScope.follow(harness: EpisodeDownloadHarness) {
        backgroundScope.launch { harness.downloads.waitingByLane(sourcesChanged).collect { lanes -> seen += lanes.mapValues { (_, chapters) -> chapters.map { it.entry } } } }
        runCurrent()
    }
}
