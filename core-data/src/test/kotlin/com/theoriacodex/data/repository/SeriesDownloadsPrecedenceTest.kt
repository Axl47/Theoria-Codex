package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesDownloadsPrecedenceTest {
    @get:Rule val folder = TemporaryFolder()

    private val id = EpisodeDownloadHarness.SERIES
    private val anime = Series(id, "Title")
    private val elsewhere = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_8"), "/anime/2")
    private val transport = FakeSeriesTransport()
    private val segments = (1..6).map { "$HOST/s$it.ts" }

    @Test fun `new episodes of a followed anime set to download them queue on the automatic lane (ADR 0298)`() = runTest {
        val update = SeriesUpdate(anime, listOf(SeriesEntry("/e1", "1")))
        val off = harness(StoredSeries(anime, followed = true))
        off.downloads.downloadNew(update)
        assertEquals(emptyList<String>(), off.scheduled)

        val on = harness(StoredSeries(anime, followed = true, downloadNewChapters = true))
        on.downloads.downloadNew(update)

        assertEquals(listOf("automatic"), on.scheduled)
        assertEquals(DrainResult(downloaded = 1), on.downloads.drain(automatic = true))
    }

    @Test fun `a tapped download interrupts an automatic episode, which stays queued with its partial and finishes later without refetching (ADR 0298)`() = runTest {
        val harness = harness()
        transport.answer = { if (it in segments.drop(4)) awaitCancellation() }
        harness.downloads.download(id, listOf("/e1"), automatic = true)
        val automatic = async { harness.downloads.drain(automatic = true) }
        advanceUntilIdle()

        harness.downloads.download(id, listOf("/p1"))
        assertEquals(DrainResult(downloaded = 1), harness.downloads.drain(automatic = false))

        assertEquals(DrainResult(downloaded = 0, retry = true), automatic.await())
        assertEquals(mapOf("/e1" to ChapterDownload.Queued(null), "/p1" to ChapterDownload.OnDevice), harness.downloads.states(id).first())
        assertEquals(setOf("/e1"), harness.store.load().partials.values.single().keys.map { it.sourcePostId }.toSet())

        transport.answer = {}
        transport.requests.clear()
        assertEquals(DrainResult(downloaded = 1), harness.downloads.drain(automatic = true))
        assertEquals(segments.drop(4), transport.requests.filter { it.endsWith(".ts") })
    }

    @Test fun `asking for the episode an automatic run is fetching continues it on the user's lane without refetching (ADR 0027)`() = runTest {
        val harness = harness()
        transport.answer = { if (it in segments.drop(4)) awaitCancellation() }
        harness.downloads.download(id, listOf("/e1"), automatic = true)
        val automatic = async { harness.downloads.drain(automatic = true) }
        advanceUntilIdle()

        harness.downloads.download(id, listOf("/e1"))
        assertEquals(listOf("automatic", "user"), harness.scheduled)
        transport.answer = {}
        transport.requests.clear()

        assertEquals(DrainResult(downloaded = 1), harness.downloads.drain(automatic = false))
        assertEquals(segments.drop(4), transport.requests.filter { it.endsWith(".ts") })
        assertEquals(0, automatic.await().downloaded)
        assertEquals(mapOf("/e1" to ChapterDownload.OnDevice), harness.downloads.states(id).first())
    }

    @Test fun `an episode the user asks for keeps its progress and its partial while the automatic run still has it, and leaves the queue once saved (ADR 0027)`() = runTest {
        val harness = harness()
        val failing = CompletableDeferred<Unit>()
        transport.answer = { if (it in segments.drop(4)) failing.await() }
        harness.downloads.download(id, listOf("/e1"), automatic = true)
        val held = async { harness.downloads.drain(automatic = true) }
        advanceUntilIdle()
        val progress = harness.downloads.states(id).first().getValue("/e1")

        harness.downloads.download(id, listOf("/e1"))
        assertEquals(progress, harness.downloads.states(id).first().getValue("/e1"))
        failing.completeExceptionally(TransitFailed(IOException("Connection reset")))
        assertEquals(DrainResult(downloaded = 0, retry = true), held.await())

        transport.answer = {}
        transport.requests.clear()
        assertEquals(DrainResult(downloaded = 0), harness.downloads.drain(automatic = true))
        assertEquals(DrainResult(downloaded = 1), harness.downloads.drain(automatic = false))
        assertEquals(segments.drop(4), transport.requests.filter { it.endsWith(".ts") })

        val saving = CompletableDeferred<Unit>()
        transport.answer = { saving.await() }
        harness.downloads.download(id, listOf("/e2"), automatic = true)
        val finishing = async { harness.downloads.drain(automatic = true) }
        advanceUntilIdle()
        harness.downloads.download(id, listOf("/e2"))
        saving.complete(Unit)

        assertEquals(DrainResult(downloaded = 1), finishing.await())
        assertEquals(DrainResult(downloaded = 0), harness.downloads.drain(automatic = false))
    }

    @Test fun `an automatic drain does not wait for a user's lane that is only held (ADR 0298)`() = runTest {
        val harness = harness(StoredSeries(anime), StoredSeries(Series(elsewhere, "Other")))
        harness.off = setOf(elsewhere.source)
        harness.downloads.download(elsewhere, listOf("/e1"))
        assertEquals(DrainResult(downloaded = 0), harness.downloads.drain(automatic = false))
        harness.downloads.download(id, listOf("/e1"), automatic = true)

        assertEquals(DrainResult(downloaded = 1), harness.downloads.drain(automatic = true))
    }

    @Test fun `a user's drain that ends, finished or stopped, schedules the automatic lane again when it has entries (ADR 0298)`() = runTest {
        val harness = harness()
        harness.downloads.download(id, listOf("/p1"))
        harness.downloads.drain(automatic = false)
        assertEquals(listOf("user"), harness.scheduled)

        harness.downloads.download(id, listOf("/e1"), automatic = true)
        harness.scheduled.clear()
        harness.downloads.drain(automatic = false)
        assertEquals(listOf("automatic"), harness.scheduled)

        harness.downloads.download(id, listOf("/e2"))
        harness.scheduled.clear()
        transport.answer = { awaitCancellation() }
        val stopped = async { harness.downloads.drain(automatic = false) }
        advanceUntilIdle()
        stopped.cancelAndJoin()
        assertEquals(listOf("automatic"), harness.scheduled)
    }

    private fun TestScope.harness(vararg stored: StoredSeries = arrayOf(StoredSeries(anime))): EpisodeDownloadHarness {
        segments.forEach { transport.bodies[it] = it.encodeToByteArray() }
        transport.serve("$HOST/index.m3u8", HlsMedia(segments.map { HlsSegment(it, null, 4_000_000, 0, 0, null, null) }, ended = true, protected = false))
        return EpisodeDownloadHarness(folder.root, ENTRIES, this, transport, stored.toList()).also { it.streams = { listOf(MediaStream("$HOST/index.m3u8", "1080p", mime = HLS_MIME)) } }
    }

    private companion object {
        const val HOST = "https://video.test"
        val ENTRIES = listOf("/e1", "/e2", "/p1").mapIndexed { order, address -> StoredSeriesEntry(SeriesEntry(address, address), sourceOrder = order, firstSeenAtEpochMs = 0) }
    }
}
