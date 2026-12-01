package com.theoriacodex.app.media.spool

import android.app.Application
import android.net.Uri
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.request.Options
import coil.request.Parameters
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.media.PreparedGifMetadata
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.isHttpNotFound
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.tinyDelayGif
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
import okhttp3.Headers.Companion.headersOf
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    private suspend fun fetch(
        spool: MediaSpool,
        factory: SpoolGifFetcher.Factory = factory(spool),
        kind: ProgressiveGif = ProgressiveGif.FEED_CARD,
    ): SourceResult {
        val loader = ImageLoader.Builder(context).components {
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
            parameters = Parameters.Builder().set(PROGRESSIVE_GIF_PARAMETER, kind).build(),
        )
        val uri = Uri.parse(URL)
        var index = 0
        while (true) {
            val (fetcher, at) = requireNotNull(loader.components.newFetcher(uri, options, loader, index))
            fetcher.fetch()?.let { return it as SourceResult }
            index = at + 1
        }
    }

    private fun factory(spool: MediaSpool, starts: MutableList<MediaStart> = mutableListOf()) =
        SpoolGifFetcher.Factory({ spool }, newStart = { surface -> MediaStart(MediaKind.GIF, surface, log = log).also { synchronized(starts) { starts += it } } })

    private fun spool(host: ScriptedMediaHost) = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS)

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
    }
}
