package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicJsonFileStore
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SeriesDownloadQueueTest {
    @get:Rule val folder = TemporaryFolder()

    private val moss = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/moss")
    private val salt = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_8"), "/salt")
    private val wifi = MutableStateFlow(WaitsForWifi())
    private val sourcesChanged = MutableStateFlow(0)
    private var off = emptySet<SourceKey>()
    private var onPage: suspend (String) -> Unit = {}
    private val transport = object : FakeSeriesTransport() {
        override suspend fun answered(url: String) = onPage(url)
    }

    @Test fun `the user's downloads come first, one series at a time as the queue has them, and an interleaved series is named again`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1"), automatic = true)
        downloads.download(salt, listOf("/s1"))
        downloads.download(moss, listOf("/m2", "/m3"))
        downloads.download(salt, listOf("/s2"))
        val queue = watched(downloads)

        assertEquals(listOf("Salt: s1", "Moss: m2 m3", "Salt: s2", "Moss: m1"), queue.lines())
    }

    @Test fun `the sheet's order is the order downloads really start in, past a source held after a failure (ADR 0027)`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1", "/m2"))
        downloads.download(salt, listOf("/s1", "/s2"))
        downloads.download(moss, listOf("/m3"), automatic = true)
        val queue = watched(downloads)
        var lost = true
        val started = mutableListOf<String>()
        val shown = mutableListOf<String>()
        onPage = { url ->
            if (started.lastOrNull() != url.entry) {
                started += url.entry
                shown += firstShown(queue)
            }
            if (lost && url.entry == "m1") throw IOException("Lost")
        }

        downloads.drain(automatic = false)
        advanceUntilIdle()
        assertEquals(listOf("Moss: m3 m1 (RETRYING) m2"), queue.lines())
        downloads.drain(automatic = true)
        lost = false
        downloads.drain(automatic = false)

        assertEquals(listOf("m1", "s1", "s2", "m3", "m1", "m2"), started)
        assertEquals(started, shown)
    }

    @Test fun `an entry of a source passed over in this run stands behind what this run still fetches`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1", "/m2"))
        downloads.download(salt, listOf("/s1", "/s2"))
        val queue = watched(downloads)
        onPage = { url -> if (url.entry == "m1") throw IOException("Lost") else awaitCancellation() }

        backgroundScope.launch { downloads.drain(automatic = false) }
        advanceTimeBy(LONG_ENOUGH)

        assertEquals(listOf("Salt: s1 (fetching) s2", "Moss: m1 (RETRYING) m2"), queue.lines())
    }

    @Test fun `a request made while a failed source waits, or a source turned on in mid-run, puts the queue back in the order the next fetch takes`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1"))
        val queue = watched(downloads)
        onPage = { throw IOException("Lost") }
        downloads.drain(automatic = false)
        downloads.download(salt, listOf("/s1", "/s2"))
        runCurrent()
        assertEquals(listOf("Moss: m1 (RETRYING)", "Salt: s1 s2"), queue.lines())

        onPage = { awaitCancellation() }
        off = setOf(moss.source)
        sourcesChanged.value++
        backgroundScope.launch { downloads.drain(automatic = false) }
        runCurrent()
        assertEquals(listOf("Salt: s1 (fetching) s2", "Moss: m1 (SOURCE_OFF)"), queue.lines())
        off = emptySet()
        sourcesChanged.value++
        runCurrent()
        assertEquals(listOf("Salt: s1 (fetching)", "Moss: m1 (RETRYING)", "Salt: s2"), queue.lines())
    }

    @Test fun `an automatic download the user asks for while it is fetched keeps its place, its progress and the count`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1", "/m2"), automatic = true)
        val queue = watched(downloads)
        val gate = CompletableDeferred<Unit>()
        onPage = { url -> if (url == "$PAGES/m1/2") gate.await() }
        val drain = backgroundScope.launch { downloads.drain(automatic = true) }
        runCurrent()

        downloads.download(moss, listOf("/m1"))
        runCurrent()
        assertEquals(listOf("Moss: m1 (fetching) m2"), queue.lines())
        assertEquals(QueueProgress(0, 2, 0.5f), queue.progress.value)

        gate.complete(Unit)
        drain.join()
        runCurrent()
        assertEquals(null, queue.progress.value)
        assertEquals(setOf("/m1", "/m2"), downloads.downloaded(moss))
    }

    @Test fun `a cancel that lands after the download finished keeps the copy (ADR 0027)`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1"))
        val queue = watched(downloads)
        downloads.drain(automatic = false)

        queue.cancel(moss, "/m1")

        assertEquals(setOf("/m1"), downloads.downloaded(moss))
    }

    @Test fun `what waits for Wi-Fi stands apart behind what does not, and an entry whose source is off comes last`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1"), automatic = true)
        downloads.download(salt, listOf("/s1"))
        downloads.download(moss, listOf("/m2"))
        val queue = watched(downloads)

        wifi.value = WaitsForWifi(automatic = true)
        runCurrent()
        assertEquals(listOf("Salt: s1", "Moss: m2", "Wi-Fi Moss: m1"), queue.lines())

        off = setOf(salt.source)
        sourcesChanged.value++
        wifi.value = WaitsForWifi(user = true, automatic = true)
        runCurrent()
        assertEquals(listOf("Wi-Fi Moss: m2 m1", "Salt: s1 (SOURCE_OFF)"), queue.lines())
    }

    @Test fun `the count grows as downloads finish, leaves out what was cancelled, and starts again once the queue has been empty (ADR 0027)`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1", "/m2", "/m3"))
        val queue = watched(downloads)
        assertEquals(QueueProgress(0, 3, null), queue.progress.value)

        val gate = CompletableDeferred<Unit>()
        onPage = { url -> if (url == "$PAGES/m2/2") gate.await() }
        val drain = backgroundScope.launch { downloads.drain(automatic = false) }
        runCurrent()
        assertEquals(QueueProgress(1, 3, 0.5f), queue.progress.value)
        queue.cancel(moss, "/m3")
        runCurrent()
        assertEquals(QueueProgress(1, 2, 0.5f), queue.progress.value)

        drain.cancelAndJoin()
        downloads.download(moss, listOf("/m3"))
        runCurrent()
        assertEquals("a request between two runs goes on counting", QueueProgress(1, 3, null), queue.progress.value)

        gate.complete(Unit)
        downloads.drain(automatic = false)
        runCurrent()
        assertEquals(null, queue.progress.value)
        assertEquals(emptyList<String>(), queue.lines())

        downloads.download(salt, listOf("/s1"))
        runCurrent()
        assertEquals(QueueProgress(0, 1, null), queue.progress.value)
        queue.cancelAll()
        runCurrent()
        assertEquals(null, queue.progress.value)
    }

    @Test fun `the ring never steps back as a download finishes, and pages fetched never rebuild the sheet`() = runTest {
        val downloads = downloads()
        downloads.download(moss, listOf("/m1", "/m2", "/m3"))
        val shares = mutableListOf<Float>()
        val sheets = mutableListOf<List<QueuedRun>?>()
        val queue = watched(downloads)
        backgroundScope.launch(StandardTestDispatcher(testScheduler)) { queue.progress.collect { it?.let { shares += it.share } } }
        backgroundScope.launch { queue.runs.collect { sheets += it } }

        downloads.drain(automatic = false)
        runCurrent()

        assertEquals(shares.sorted(), shares)
        assertEquals(sheets.distinct(), sheets)
    }

    private suspend fun firstShown(queue: SeriesDownloadQueue): String {
        delay(1)
        return queue.runs.value.orEmpty().first().entries.first().title
    }

    private fun TestScope.watched(downloads: SeriesDownloads) =
        SeriesDownloadQueue(downloads, repository, sourcesChanged, wifi, backgroundScope).also { queue ->
            backgroundScope.launch { queue.runs.collect {} }
            backgroundScope.launch { queue.progress.collect {} }
            runCurrent()
        }

    private fun SeriesDownloadQueue.lines() = runs.value.orEmpty().map { run ->
        val entries = run.entries.joinToString(" ") { entry -> entry.title + (entry.hold?.let { " ($it)" } ?: if (entry.fetching) " (fetching)" else "") }
        "${if (run.waitsForWifi) "Wi-Fi " else ""}${run.title}: $entries"
    }

    private val repository = StoredSeriesFake(
        listOf(StoredSeries(Series(moss, "Moss")), StoredSeries(Series(salt, "Salt"))),
        listOf("m1", "m2", "m3", "s1", "s2").mapIndexed { order, name -> StoredSeriesEntry(SeriesEntry("/$name", name), order, firstSeenAtEpochMs = 0) },
    )

    private fun TestScope.downloads(): SeriesDownloads {
        val io = StandardTestDispatcher(testScheduler)
        return SeriesDownloads(
            store = OfflineMediaStore(folder.root.resolve("downloads"), io),
            queueFile = folder.root.resolve("queue.json"),
            repository = repository,
            source = { key ->
                MediaSource(key) { entry -> EntryMedia.Pages((1..2).map { ImageRef(url = "$PAGES${entry.address}/$it", localPath = null, mime = null) }) }
                    .takeIf { key !in off }
            },
            covers = { null },
            transport = transport,
            scheduler = object : DownloadScheduler {
                override suspend fun schedule(automatic: Boolean) = Unit
                override suspend fun ensureScheduled(automatic: Boolean) = Unit
            },
            deleteAfterReading = { false },
            files = AtomicJsonFileStore(io),
        )
    }

    private val String.entry get() = removePrefix("$PAGES/").substringBefore('/')

    private companion object {
        const val PAGES = "https://pages.test"
        const val LONG_ENOUGH = 60_000L
    }
}
