package com.theoriacodex.app.media.spool

import android.app.Application
import android.graphics.ImageDecoder
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Looper
import coil.EventListener
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.decode.ImageSource
import coil.disk.DiskCache
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.Options
import coil.request.SuccessResult
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.media.PreparedGifMetadata
import com.theoriacodex.app.media.UndecodableImageEviction
import com.theoriacodex.app.media.decodeFailure
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.isHttpNotFound
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.tinyDelayGif
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Headers.Companion.headersOf
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SpoolGifFetcherTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val log = MediaTimingLog(debugEnabled = false)
    private val fallbacks = AtomicInteger()

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a feed card joins the Viewer's running download, one request on the wire, and decodes the prepared file in place (ADR 0230, 0235)`() = fetchTest {
        val gif = tinyDelayGif()
        val host = ScriptedMediaHost(gif.bytes).apply { holdWholeAfter = 20 }
        val spool = spool(host)
        val viewerLease = CompletableDeferred<SpoolLease>()
        val viewer = scope.async {
            spool.open(SpoolRequest(URL, mapOf(REFERER_HEADER to REFERER)), AdmissionRole.VISIBLE_CARD) { lease ->
                viewerLease.complete(lease)
                lease.awaitPreparedGif().file.readBytes()
            }
        }
        viewerLease.await().views.first { view -> view.contiguousPrefix >= 20 }
        val starts = mutableListOf<MediaStart>()
        val feed = scope.async { fetch(spool, factory(spool, starts)) }
        while (starts.singleOrNull()?.path == null) delay(POLL_MS)
        host.release()

        val result = feed.await()
        val file = requireNotNull(result.source.fileOrNull()).toFile()
        assertEquals(1, host.requests.size)
        assertEquals(DataSource.NETWORK, result.dataSource)
        assertSame(PreparedGifMetadata, result.source.metadata)
        assertEquals(listOf(10, 10, 2, 10), gif.allDelayOffsets.map { file.readBytes()[it].toInt() })
        assertEquals(file.readBytes().toList(), viewer.await().toList())
        result.source.close()
        val event = log.snapshot().single().event
        assertEquals(MediaKind.GIF to MediaSurface.FEED, event.kind to event.surface)
        assertEquals(MediaStartPath.JOINED, event.path)
        assertEquals(0, fallbacks.get())
    }

    @Test
    fun `a finished feed GIF is a disk hit with no request, and its start path says so (ADR 0227, 0235)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = spool(host)
        fetch(spool).source.close()
        val again = fetch(spool)

        assertEquals(DataSource.DISK, again.dataSource)
        assertEquals(1, host.requests.size)
        assertEquals(listOf(MediaStartPath.NETWORK, MediaStartPath.CACHE), log.snapshot().map { it.event.path })
    }

    @Test
    fun `a feed card times its first committed bytes while the rest is still held, only when it started the download, not for a join or a finished file (ADR 0227, 0235)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes).apply { holdWholeAfter = 20 }
        val spool = spool(host)
        val starts = mutableListOf<MediaStart>()
        val started = scope.async { fetch(spool, factory(spool, starts)) }
        while (synchronized(starts) { starts.singleOrNull()?.path } == null) delay(POLL_MS)
        spool.open(SpoolRequest(URL, mapOf(REFERER_HEADER to REFERER)), AdmissionRole.VISIBLE_CARD) { it.views.first { view -> view.contiguousPrefix >= 20 } }
        val first = synchronized(starts) { starts.single() }
        while (!first.hasFirstByte) delay(POLL_MS)
        val joined = scope.async { fetch(spool, factory(spool, starts)) }
        while (synchronized(starts) { starts.count { it.path != null } } < 2) delay(POLL_MS)
        host.release()
        started.await().source.close()
        joined.await().source.close()
        fetch(spool).source.close()

        val firstBytes = log.snapshot().associate { it.event.path to it.event.firstByteMs }
        assertEquals(setOf(MediaStartPath.NETWORK, MediaStartPath.JOINED, MediaStartPath.CACHE), firstBytes.keys)
        assertTrue(requireNotNull(firstBytes[MediaStartPath.NETWORK]) >= 0)
        assertEquals(null, firstBytes[MediaStartPath.JOINED])
        assertEquals(null, firstBytes[MediaStartPath.CACHE])
        assertEquals(1, host.requests.size)
    }

    @Test
    fun `only a feed card is timed, while a feed preload and the Viewer's fallback image record no start of their own (ADR 0227, 0235)`() = fetchTest {
        val spool = spool(ScriptedMediaHost(tinyDelayGif().bytes))
        fetch(spool, kind = ProgressiveGif.FEED_PRELOAD).source.close()
        fetch(spool, kind = ProgressiveGif.VIEWER_FALLBACK).source.close()

        assertTrue(log.snapshot().isEmpty())
    }

    @Test
    fun `an HTTP error fails once without a second request, and a 404 still triggers URL recovery (ADR 0235)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes).apply { status = HTTP_NOT_FOUND }

        val failure = runCatching { fetch(spool(host)) }.exceptionOrNull()

        assertTrue(failure is SpoolFailure.Http)
        assertTrue(isHttpNotFound(requireNotNull(failure)))
        assertEquals(1, host.requests.size)
        assertEquals(0, fallbacks.get())
    }

    @Test
    fun `a GIF over the spool cap, a redirect the spool refuses, a body that is not media or one it cannot fetch falls back to Coil's own fetcher, and a known oversize skips the spool (ADR 0235)`() = fetchTest {
        val large = ScriptedMediaHost(tinyDelayGif().bytes)
        val capped = MediaSpool(temporary.newFolder(), large.client, SpoolPolicy(maxBytes = 16, firstChunk = 8, maxChunk = 16), scope = scope, stallMs = STALL_MS)
        val factory = factory(capped)
        fetch(capped, factory)
        fetch(capped, factory)
        assertEquals(1, large.requests.size)
        assertEquals(2, fallbacks.get())

        val stalled = ScriptedMediaHost(tinyDelayGif().bytes).apply { stalls = STALLS }
        fetch(spool(stalled))
        assertEquals(3, fallbacks.get())

        val redirected = ScriptedMediaHost(tinyDelayGif().bytes).apply { status = HTTP_FOUND }
        fetch(spool(redirected))
        assertEquals(1, redirected.requests.size)
        assertEquals(4, fallbacks.get())

        val page = ScriptedMediaHost("<html>no media here</html>".toByteArray())
        fetch(spool(page))
        assertEquals(1, page.requests.size)
        assertEquals(5, fallbacks.get())
    }

    @Test
    fun `the fetcher holds its file until Coil closes the source, so eviction cannot delete it before decoding (ADR 0235)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = MediaSpool(temporary.newFolder(), host.client, budget = SpoolBudget(maxFiles = 1), scope = scope, stallMs = STALL_MS)
        val held = fetch(spool)
        val file = requireNotNull(held.source.fileOrNull()).toFile()

        spool.open(SpoolRequest("https://media.test/other.gif", emptyMap()), AdmissionRole.VISIBLE_CARD) { it.awaitComplete() }

        assertTrue(file.isFile)
        held.source.close()
    }

    @Test
    fun `a host that throttles every range still loads, for a feed card resuming after a stall and for the Viewer's fallback image (ADR 0233, 0235)`() = runBlocking(Dispatchers.IO) {
        withTimeout(THROTTLED_TIMEOUT_MS) {
            val policy = SpoolPolicy(firstChunk = 8, maxChunk = 16)
            for (kind in listOf(ProgressiveGif.FEED_CARD, ProgressiveGif.VIEWER_FALLBACK)) {
                val host = ScriptedMediaHost(tinyDelayGif().bytes).apply { throttleRanges = true; stalls = 1; stallAfter = 20 }
                val spool = MediaSpool(temporary.newFolder(), host.client, policy, scope = scope, stallMs = STALL_MS)
                val result = fetch(spool, kind = kind)
                assertEquals(host.bytes.size.toLong(), requireNotNull(result.source.fileOrNull()).toFile().length())
                result.source.close()
                assertTrue("$kind: no range was throttled", host.throttledRanges.get() >= 1)
                assertTrue("$kind: the stalled GET was not replaced", host.wholeRequests >= 2)
            }
            assertEquals(0, fallbacks.get())
        }
    }

    @Test
    fun `a download given up as a trickle fails the load for a feed card and the Viewer's fallback image, and Coil never fetches it itself (ADR 0233, 0235)`() = fetchTest {
        for (kind in listOf(ProgressiveGif.FEED_CARD, ProgressiveGif.VIEWER_FALLBACK)) {
            val host = ScriptedMediaHost(tinyDelayGif().bytes).apply { stalls = Int.MAX_VALUE; stallAfter = 1 }
            val spool = MediaSpool(temporary.newFolder(), host.client, SpoolPolicy(trickleMs = 250), scope = scope, stallMs = STALL_MS)

            val failure = runCatching { fetch(spool, kind = kind) }.exceptionOrNull()

            assertTrue("$kind: $failure", failure?.isTrickledDownload() == true || failure?.cause?.isTrickledDownload() == true)
        }
        assertEquals(0, fallbacks.get())
    }

    @Test
    fun `a GIF that fails to decode is discarded through the eviction hook, so each load fetches it once and nothing fetches it again by itself (ADR 0237)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = spool(host)
        val factory = factory(spool)
        repeat(LOADS) { load ->
            val failing = Load(spool, factory)
            val file = failing.served()
            failing.fail()
            while (file.exists()) delay(POLL_MS)
            delay(QUIET_MS)
            assertEquals(load + 1, host.requests.size)
        }
        val kept = Load(spool, factory)
        val file = kept.served()
        kept.fail(ImageDecoder.DecodeException.SOURCE_EXCEPTION)
        delay(QUIET_MS)

        assertTrue(file.isFile)
        assertEquals(DataSource.DISK, fetch(spool, factory).also { it.source.close() }.dataSource)
        assertEquals(LOADS + 1, host.requests.size)
    }

    @Test
    fun `a late decode error from an earlier load never discards the download that replaced its file (ADR 0237)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = spool(host)
        val factory = factory(spool)
        val first = Load(spool, factory)
        val late = Load(spool, factory)
        val broken = first.served()
        assertEquals(broken, late.served())
        first.fail()
        while (broken.exists()) delay(POLL_MS)
        val file = Load(spool, factory).served()
        assertEquals(2, host.requests.size)

        late.fail()
        delay(QUIET_MS)

        assertTrue("the repaired download is still on disk", file.isFile)
        assertEquals(DataSource.DISK, fetch(spool, factory).also { it.source.close() }.dataSource)
        assertEquals(2, host.requests.size)
    }

    @Test
    fun `a load right after a decode error never gets the rejected file, even while its discard has not started and a stale error for the file before it arrives (ADR 0237)`() =
        fetchTest {
            val host = ScriptedMediaHost(tinyDelayGif().bytes)
            val spool = spool(host)
            val armed = AtomicBoolean(false)
            val entered = CompletableDeferred<Unit>()
            val resume = CountDownLatch(1)
            val factory = SpoolGifFetcher.Factory({
                if (armed.compareAndSet(true, false)) {
                    entered.complete(Unit)
                    resume.await()
                }
                spool
            }, newStart = { null })
            val first = Load(spool, factory)
            val stale = Load(spool, factory)
            val replaced = first.served()
            assertEquals(replaced, stale.served())
            first.fail()
            while (replaced.exists()) delay(POLL_MS)
            val rejected = Load(spool, factory)
            rejected.served()
            try {
                armed.set(true)
                rejected.fail()
                entered.await()
                stale.fail()
                val next = withTimeoutOrNull(DISCARD_MS) { fetch(spool, factory).also { it.source.close() } }
                assertNotNull("the next load finished while the rejected file's discard was still held", next)
                assertEquals("the next load downloaded the file again", 3, host.requests.size)
            } finally {
                resume.countDown()
            }
        }

    @Test
    fun `a real image loader reports a decode error to the listener of the load that served the file, so an overlapping load of another URL keeps its own file (ADR 0237)`() {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = spool(host)
        val factory = factory(spool)
        val decoding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val loader = ImageLoader.Builder(context)
            .components {
                add(factory)
                add(Decoder.Factory { _, options, _ ->
                    Decoder {
                        if (options.parameters.value<Boolean>(HELD_PARAMETER) != true) return@Decoder DecodeResult(ColorDrawable(), isSampled = false)
                        decoding.complete(Unit)
                        release.await()
                        throw decodeFailure(ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA)
                    }
                })
            }
            .eventListenerFactory(UndecodableImageEviction.factory(diskCache(), NetworkUsage::countingImageResults))
            .build()
        val headers = mapOf(REFERER_HEADER to REFERER)
        val failing = imageRequest(ProgressiveGif.FEED_CARD).newBuilder().setParameter(HELD_PARAMETER, true).build()
        val other = imageRequest(ProgressiveGif.FEED_CARD).newBuilder().data("$URL?other").build()

        val failed = loader.enqueue(failing).job
        onMain { decoding.await() }
        assertTrue(onMain { loader.execute(other) } is SuccessResult)
        assertNotNull(spool.keptFile(SpoolRequest(URL, headers).key))
        release.complete(Unit)

        assertTrue(onMain { failed.await() } is ErrorResult)
        assertNotNull(
            "the decode error discarded the file its own load decoded",
            onMain { withTimeoutOrNull(DISCARD_MS) { while (spool.keptFile(SpoolRequest(URL, headers).key) != null) delay(POLL_MS) } },
        )
        assertNotNull("the other load's file was kept", spool.keptFile(SpoolRequest("$URL?other", headers).key))
        assertEquals(2, host.requests.size)
    }

    private inner class Load(
        private val spool: MediaSpool,
        private val factory: SpoolGifFetcher.Factory,
        private val cache: DiskCache? = null,
        kind: ProgressiveGif = ProgressiveGif.FEED_CARD,
    ) {
        private val image = imageRequest(kind)
        private val listener = UndecodableImageEviction.factory(cache ?: diskCache()).create(image)

        suspend fun source(): SourceResult = fetch(spool, factory, image = image, cache = cache, listener = listener)

        suspend fun served(): java.io.File = source().let { result ->
            try {
                requireNotNull(result.source.fileOrNull()).toFile()
            } finally {
                result.source.close()
            }
        }

        fun fail(error: Int = ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA) =
            listener.onError(image, ErrorResult(null, image, decodeFailure(error)))
    }

    private fun <T> onMain(block: suspend () -> T): T {
        val running = scope.async { block() }
        val main = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!running.isCompleted) {
            check(System.currentTimeMillis() < deadline) { "The image loader did not finish" }
            main.idle()
            Thread.sleep(POLL_MS)
        }
        return runBlocking { running.await() }
    }

    @Test
    fun `the Viewer's fallback image opens the Viewer's own file, so a GIF the Viewer's player rejects is downloaded once (ADR 0235, 0237)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = spool(host)
        val release = CompletableDeferred<Unit>()
        val viewerFile = CompletableDeferred<java.io.File>()
        val viewer = scope.async {
            spool.open(SpoolRequest(URL, mapOf(REFERER_HEADER to REFERER)), AdmissionRole.ACTIVE) { lease ->
                viewerFile.complete(lease.awaitComplete())
                release.await()
            }
        }
        val file = viewerFile.await()

        val result = fetch(spool, kind = ProgressiveGif.VIEWER_FALLBACK)
        val opened = result.source.fileOrNull()?.toFile()
        result.source.close()

        assertEquals(file, opened)
        assertEquals(DataSource.DISK, result.dataSource)
        assertEquals(0, fallbacks.get())
        assertEquals(1, host.requests.size)
        release.complete(Unit)
        viewer.await()
    }

    @Test
    fun `a decode error that arrives after the fetcher stopped holding the file still discards the file that load decoded (ADR 0237)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = spool(host)
        val factory = SpoolGifFetcher.Factory({ spool }, holdTimeoutMs = SHORT_HOLD_MS, newStart = { null })
        val key = SpoolRequest(URL, mapOf(REFERER_HEADER to REFERER)).key
        val slow = Load(spool, factory)
        val source = slow.source().source
        val file = requireNotNull(source.fileOrNull()).toFile()
        while (spool.audit().entries[key]?.leases?.value?.isEmpty() != true) delay(POLL_MS)
        assertTrue("the hold ended while the file it served was still the key's file", file.isFile)

        slow.fail()
        val discarded = withTimeoutOrNull(DISCARD_MS) { while (file.exists()) delay(POLL_MS) }
        source.close()

        assertNotNull("the late error discarded the file that load decoded", discarded)
        assertEquals(DataSource.NETWORK, fetch(spool, factory).also { it.source.close() }.dataSource)
        assertEquals(2, host.requests.size)
    }

    @Test
    fun `a decode error from a load the fetcher stopped holding never discards the download that replaced its file (ADR 0237)`() = fetchTest {
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val spool = spool(host)
        val factory = SpoolGifFetcher.Factory({ spool }, holdTimeoutMs = SHORT_HOLD_MS, newStart = { null })
        val key = SpoolRequest(URL, mapOf(REFERER_HEADER to REFERER)).key
        val slow = Load(spool, factory)
        val source = slow.source().source
        while (spool.audit().entries[key]?.leases?.value?.isEmpty() != true) delay(POLL_MS)
        val first = requireNotNull(spool.audit().entries[key])
        val expired = first.final.length()
        spool.clear()
        host.bytes = tinyDelayGif(listOf(0, 1, 2, 0, 0)).bytes
        val replacement = Load(spool, factory).served()
        assertEquals("the replacement took the path the expired source still names", first.final, replacement)
        assertNotEquals(expired, replacement.length())
        assertArrayEquals("the expired source reads the replacement", replacement.readBytes(), source.source().readByteArray())

        slow.fail()
        delay(QUIET_MS)
        source.close()

        assertTrue("the replacement is still on disk", replacement.isFile)
        assertEquals(DataSource.DISK, fetch(spool, factory).also { it.source.close() }.dataSource)
        assertEquals(2, host.requests.size)
    }

    @Test
    fun `a download seeded from Coil's cache before the error removed that copy serves it once, and its own decode failure ends it (ADR 0237)`() =
        fetchTest {
            val host = ScriptedMediaHost(tinyDelayGif().bytes)
            val spool = spool(host)
            val factory = factory(spool)
            val cache = diskCache()
            requireNotNull(cache.openEditor(URL)).run {
                cache.fileSystem.write(data) { write(tinyDelayGif().bytes) }
                cache.fileSystem.write(metadata) {}
                commit()
            }
            val key = SpoolRequest(URL, mapOf(REFERER_HEADER to REFERER)).key
            val first = Load(spool, factory, cache = cache)
            first.served()
            while (spool.audit().entries[key]?.leases?.value?.isEmpty() != true) delay(POLL_MS)
            val evicted = spool.audit().entries[key]
            spool.clear()
            val second = Load(spool, factory, cache = cache)
            val reseeded = second.served()
            val replacement = requireNotNull(spool.audit().entries[key])
            assertNotSame(evicted, replacement)
            assertEquals("both loads were seeded from Coil's copy", 0, host.requests.size)

            first.fail()
            delay(QUIET_MS)

            assertNull("the error removed Coil's copy", cache.openSnapshot(URL))
            assertSame("the late error named the evicted entry", replacement, spool.audit().entries[key])
            second.fail()
            while (reseeded.exists()) delay(POLL_MS)
            Load(spool, factory, cache = cache).served()
            assertEquals("the next load downloaded the file", 1, host.requests.size)
        }

    @Test
    fun `loads that attach to an adopted file before its first decode error all get it, and no load that starts after that error does (ADR 0237)`() = fetchTest {
        val broken = paddedGif(delays = listOf(5, 5, 5, 5)).bytes
        val host = ScriptedMediaHost(tinyDelayGif().bytes)
        val directory = temporary.newFolder()
        val left = java.io.File(directory, SpoolRequest(URL, mapOf(REFERER_HEADER to REFERER)).key).apply {
            writeBytes(broken)
            assertTrue(setLastModified(System.currentTimeMillis() - EARLIER_RUN_MS))
        }
        val spool = spool(host, directory)
        val factory = factory(spool)
        val first = Load(spool, factory)
        val second = Load(spool, factory, kind = ProgressiveGif.VIEWER_FALLBACK)
        val sources = listOf(first, second).map { it.source().source }

        sources.forEach { source ->
            assertEquals(left, requireNotNull(source.fileOrNull()).toFile())
            assertArrayEquals(broken, requireNotNull(source.fileOrNull()).toFile().readBytes())
        }
        assertEquals("both loads got the file the earlier run left", 0, host.requests.size)

        first.fail()
        val third = fetch(spool, factory)
        val repaired = requireNotNull(third.source.fileOrNull()).toFile()
        third.source.close()
        assertEquals(DataSource.NETWORK, third.dataSource)
        assertNotEquals(left, repaired)

        second.fail()
        delay(QUIET_MS)
        sources.forEach { it.close() }

        assertEquals("the second report named the discarded copy", repaired, Load(spool, factory).served())
        assertEquals(1, host.requests.size)
    }

    private fun diskCache() = DiskCache.Builder().directory(temporary.newFolder().toOkioPath()).maxSizeBytes(DISK_CACHE_BYTES).build()

    private fun imageRequest(kind: ProgressiveGif) = ImageRequest.Builder(context)
        .data(URL)
        .headers(headersOf(REFERER_HEADER, REFERER))
        .setParameter(PROGRESSIVE_GIF_PARAMETER, kind)
        .build()

    private suspend fun fetch(
        spool: MediaSpool,
        factory: SpoolGifFetcher.Factory = factory(spool),
        kind: ProgressiveGif = ProgressiveGif.FEED_CARD,
        image: ImageRequest = imageRequest(kind),
        cache: DiskCache? = null,
        listener: EventListener = EventListener.NONE,
    ): SourceResult {
        val loader = ImageLoader.Builder(context).apply { if (cache != null) diskCache(cache) }.components {
            add(factory)
            add(Fetcher.Factory<Uri> { _, _, _ ->
                Fetcher {
                    fallbacks.incrementAndGet()
                    SourceResult(ImageSource(Buffer().writeUtf8("coil"), context), null, DataSource.NETWORK)
                }
            })
        }.build()
        val options = Options(
            context,
            headers = headersOf(REFERER_HEADER, REFERER),
            parameters = image.parameters,
        )
        val uri = Uri.parse(URL)
        var index = 0
        while (true) {
            val (fetcher, at) = requireNotNull(loader.components.newFetcher(uri, options, loader, index))
            val result = fetcher.fetch()
            listener.fetchEnd(image, fetcher, options, result)
            if (result != null) return result as SourceResult
            index = at + 1
        }
    }

    private fun factory(spool: MediaSpool, starts: MutableList<MediaStart> = mutableListOf()) =
        SpoolGifFetcher.Factory({ spool }, newStart = { surface -> MediaStart(MediaKind.GIF, surface, log = log).also { synchronized(starts) { starts += it } } })

    private fun spool(host: ScriptedMediaHost, directory: java.io.File = temporary.newFolder()) =
        MediaSpool(directory, host.client, scope = scope, stallMs = STALL_MS)

    private fun fetchTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private companion object {
        const val REFERER_HEADER = "Referer"
        const val REFERER = "https://provider.test/"
        const val HTTP_NOT_FOUND = 404
        const val HTTP_FOUND = 302
        const val STALLS = 10
        const val STALL_MS = 100L
        const val TIMEOUT_MS = 20_000L
        const val THROTTLED_TIMEOUT_MS = 90_000L
        const val POLL_MS = 5L
        const val QUIET_MS = 200L
        const val LOADS = 3
        const val DISCARD_MS = 3_000L
        const val SHORT_HOLD_MS = 50L
        const val EARLIER_RUN_MS = 60_000L
        const val HELD_PARAMETER = "theoria.test.heldDecode"
        const val DISK_CACHE_BYTES = 1_000_000L
    }
}
