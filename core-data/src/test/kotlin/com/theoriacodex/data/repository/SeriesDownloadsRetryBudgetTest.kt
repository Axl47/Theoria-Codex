package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeriesDownloadsRetryBudgetTest {
    @get:Rule val folder = TemporaryFolder()

    private val id = EpisodeDownloadHarness.SERIES
    private val other = SeriesId(id.source, "/anime/2")
    private val entries = listOf("/e1", "/p1").mapIndexed { order, address -> StoredSeriesEntry(SeriesEntry(address, address), order, firstSeenAtEpochMs = 0) }
    private val series = listOf(id, other).map { StoredSeries(Series(it, "Title")) }
    private val repository = MovingSeriesFake(StoredSeriesFake(series, entries))
    private val heldAgain = DrainResult(downloaded = 0, retry = true)

    @Test fun `five holds within an hour keep a chapter queued (ADR 0292)`() = runTest {
        start().downloads.download(id, listOf("/e1"))

        repeat(5) { hold -> assertEquals(heldAgain, drain(at = 10.minutes * hold)) }

        assertEquals(setOf("/e1"), start().queued())
    }

    @Test fun `a chapter held five times over three days fails once, counted across restarts, and the lane goes on (ADR 0292)`() = runTest {
        start().downloads.download(id, listOf("/e1", "/p1"))
        repeat(4) { hold -> assertEquals(heldAgain.copy(downloaded = if (hold == 1) 1 else 0), drain(at = 18.hours * hold)) }

        val spent = DrainResult(downloaded = 0, failed = listOf(ChapterName(id, "Title", "/e1")))
        assertEquals(spent, drain(at = 3.days))

        assertEquals(emptySet<String>(), start().queued())
        assertEquals(DrainResult(downloaded = 0), drain(at = 4.days))
    }

    @Test fun `one hold lasting a week does not fail a chapter (ADR 0292)`() = runTest {
        start().downloads.download(id, listOf("/e1"))

        assertEquals(heldAgain, drain(at = Duration.ZERO))
        assertEquals(heldAgain, drain(at = 7.days))

        assertEquals(setOf("/e1"), start().queued())
    }

    @Test fun `a source that is off uses up none of the budget (ADR 0292)`() = runTest {
        start().downloads.download(id, listOf("/e1"))
        repeat(10) { day -> assertEquals(DrainResult(downloaded = 0), drain(at = 1.days * day, off = setOf(id.source))) }
        assertEquals(QueuedChapter(id, "/e1"), start().waiting())

        repeat(4) { day -> assertEquals(heldAgain, drain(at = 1.days * (10 + day))) }
        assertEquals(QueuedChapter(id, "/e1", attempts = 4, heldSinceEpochMs = 10.days.inWholeMilliseconds), start().waiting())
    }

    @Test fun `a queue file written before the budget reads with no hold counted (ADR 0292)`() = runTest {
        folder.root.resolve("queue.json").writeText("""[{"source":"${id.source.id}","series":"${id.address}","entry":"/e1","automatic":false}]""")

        assertEquals(QueuedChapter(id, "/e1"), start().waiting())
    }

    @Test fun `a switch cut off after its move has its downloads removed at the next start (ADR 0292)`() = runTest {
        val before = start()
        listOf(id, other).forEach { before.downloads.download(it, listOf("/p1")) }
        assertEquals(DrainResult(downloaded = 2), before.downloads.drain(automatic = false))
        before.downloads.download(id, listOf("/e1"))
        before.downloads.promiseRemoval(id)
        repository.moveSeries(id, series.last().series, emptyList())

        val after = start()
        after.downloads.resume()

        assertEquals(emptySet<String>(), after.downloads.downloaded(id))
        assertEquals(emptySet<String>(), after.queued())
        assertEquals(setOf("/p1"), after.downloads.downloaded(other))
        assertFalse(promised())
    }

    @Test fun `a promise whose series is still stored is dropped and removes nothing (ADR 0292)`() = runTest {
        val before = start()
        before.downloads.download(id, listOf("/p1", "/e1"))
        before.downloads.drain(automatic = false)
        before.downloads.promiseRemoval(id)
        assertTrue(promised())

        val after = start()
        after.downloads.resume()

        assertEquals(setOf("/p1"), after.downloads.downloaded(id))
        assertEquals(setOf("/e1"), after.queued())
        assertFalse(promised())
    }

    @Test fun `a switch that finishes removes its downloads and leaves no promise (ADR 0292)`() = runTest {
        val harness = start()
        harness.downloads.download(id, listOf("/p1"))
        harness.downloads.drain(automatic = false)
        val to = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_8"), "/anime/9"), "Title")
        val source = MediaSource(to.id.source) { error("unused") }

        with(harness.downloads) { assertTrue(repository.switchSource(id, source, to, ::promiseRemoval, ::withdrawRemoval, ::deleteSeries)) }

        assertEquals(emptySet<String>(), harness.downloads.downloaded(id))
        assertFalse(promised())
    }

    private suspend fun TestScope.drain(at: Duration, off: Set<SourceKey> = emptySet()): DrainResult {
        val harness = start()
        harness.now = at.inWholeMilliseconds
        harness.off = off
        return harness.downloads.drain(automatic = false)
    }

    private fun TestScope.start() = EpisodeDownloadHarness(folder.root, entries, this, FakeSeriesTransport(), repository = repository)
        .also { it.streams = { throw IOException("Lost") } }

    private suspend fun EpisodeDownloadHarness.waiting(): QueuedChapter {
        off = setOf(id.source)
        return downloads.waitingByLane(emptyFlow<Unit>()).first().getValue(false).single()
    }

    private fun promised(): Boolean {
        val promises = folder.root.resolve("series_download_removals.json")
        return promises.isFile && id.address in promises.readText()
    }
}
