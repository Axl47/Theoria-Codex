package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.app.media.spool.SpoolPolicy
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimit
import com.theoriacodex.sources.http.RateLimitInterceptor
import com.theoriacodex.sources.http.heldHost
import com.theoriacodex.sources.pixiv.PixivUgoiraMetadataCache
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class PixivUgoiraClientTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `load propagates credential cancellation without caching a partial playback`() = runTest {
        val expected = CancellationException("viewer left")
        val client = PixivUgoiraClient(
            credentialsProvider = CancellingCredentialsProvider(expected),
            httpClient = UnusedHttpClient,
        )

        var thrown: CancellationException? = null
        try {
            client.load("42", UgoiraSizeBucket.VIEWER)
        } catch (error: CancellationException) {
            thrown = error
        }

        assertNotNull(thrown)
        assertEquals(expected.message, thrown?.message)
        assertNull(client.cached("42", UgoiraSizeBucket.VIEWER))
    }

    @Test
    fun `concurrent consumers share one metadata and archive acquisition (ADR 0112)`() = runIo {
        val metadataCalls = AtomicInteger()
        val decoding = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val metadataGate = CountDownLatch(1)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(
            host = host,
            decode = { _, _, _, _ ->
                decoding.incrementAndGet()
                release.await()
                throw IOException("Undecodable fixture")
            },
            metadataFetcher = { _, _ ->
                metadataCalls.incrementAndGet()
                metadataGate.await()
                fixtureMetadata(framesJson("0001.png"))
            },
        )

        val consumers = List(8) { index ->
            async { client.load("shared", if (index % 2 == 0) UgoiraSizeBucket.CARD else UgoiraSizeBucket.VIEWER) }
        }
        yield()
        metadataGate.countDown()
        awaitUntil { decoding.get() == 2 && host.wholeRequests == 1 }
        release.complete(Unit)
        val results = consumers.awaitAll()

        assertEquals(1, metadataCalls.get())
        assertEquals(1, host.wholeRequests)
        assertTrue(results.all { result -> result.isFailure })
    }

    @Test
    fun `partial frames reach both consumers and cancelling one preserves the other (ADR 0112)`() = runTest {
        val release = CompletableDeferred<Unit>()
        val firstPartial = CompletableDeferred<Unit>()
        val secondPartial = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val client = temporaryFolder.fixtureClient(decode = { _, _, _, publish ->
            calls.incrementAndGet()
            val firstFrame = UgoiraFrame(bitmap, 50)
            publish(UgoiraPlayback(listOf(firstFrame), listOf(50, 50)))
            release.await()
            UgoiraPlayback(listOf(firstFrame, firstFrame))
        })
        val first = async {
            client.observeLoad("partial", UgoiraSizeBucket.CARD).onEach { result ->
                if (!result.getOrThrow().isComplete) firstPartial.complete(Unit)
            }.last()
        }
        val second = async {
            client.observeLoad("partial", UgoiraSizeBucket.CARD).onEach { result ->
                if (!result.getOrThrow().isComplete) secondPartial.complete(Unit)
            }.last()
        }
        try {
            firstPartial.await()
            secondPartial.await()
            assertNull(client.cached("partial", UgoiraSizeBucket.CARD))
            first.cancelAndJoin()
            assertFalse(second.isCompleted)
            release.complete(Unit)
            assertTrue(second.await().getOrThrow().isComplete)
            assertEquals(1, calls.get())
            assertFalse(bitmap.isRecycled)
            assertNotNull(client.cached("partial", UgoiraSizeBucket.CARD))
        } finally {
            release.complete(Unit)
            first.cancelAndJoin()
            second.cancelAndJoin()
        }
    }

    @Test
    fun `last departing consumer interrupts archive acquisition and a returning card retries (ADR 0112)`() = runIo {
        val host = ScriptedMediaHost(frameZip("0001.png")).apply { holdWholeAfter = 0 }
        val client = temporaryFolder.fixtureClient(timeoutMs = 600_000L, host = host)
        val first = async { client.load("returning", UgoiraSizeBucket.CARD) }
        awaitUntil { host.heldBodies.get() == 1 }
        assertEquals(1, host.wholeRequests)

        first.cancelAndJoin()
        awaitUntil { host.cancelled.get() == 1 }

        host.holdWholeAfter = Long.MAX_VALUE
        assertTrue(client.load("returning", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(2, host.requests.size)
    }

    @Test
    fun `fresh client reuses cached ZIP and timings without credentials or network`() = runIo {
        val directory = temporaryFolder.newFolder("persistent")
        val first = temporaryFolder.fixtureClient(directory)
        assertTrue(first.load("disk", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, directory.spoolFiles().size)
        val offline = ScriptedMediaHost(ByteArray(0)).apply { status = 500 }
        val reopened = temporaryFolder.fixtureClient(
            directory,
            host = offline,
            credentials = CancellingCredentialsProvider(CancellationException("Disk cache must not ask for credentials")),
            metadataFetcher = { _, _ -> error("Disk cache must not fetch metadata") },
        )

        assertTrue(reopened.load("disk", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(0, offline.requests.size)
    }


    @Test
    fun `sampling frames leaves the playback store alone, a refused post samples nothing, and a refused sign-in waits (ADR 0107)`() = runIo {
        val budget = NetworkBudget(maxBytes = 1L shl 20)
        val directory = temporaryFolder.newFolder()
        val client = temporaryFolder.fixtureClient(directory)

        assertTrue(client.sampleFrames("sampled", count = 6, sizePx = 2, budget) is FrameSample.Frames)
        assertEquals(emptyList<File>(), directory.spoolFiles())

        val refused = temporaryFolder.fixtureClient(host = ScriptedMediaHost(ByteArray(0)).apply { status = 404 })
        assertEquals(FrameSample.Refused, refused.sampleFrames("gone", count = 6, sizePx = 2, budget))

        for (status in listOf(401, 403)) {
            val forbidding = ScriptedMediaHost(ByteArray(0)).apply { this.status = status }
            val forbidden = temporaryFolder.fixtureClient(host = forbidding)
            assertEquals(FrameSample.Unreachable, forbidden.sampleFrames("blocked-$status", count = 6, sizePx = 2, budget))
            assertNull(forbidding.requests.single().header("Authorization"))
        }

        val signedOut = temporaryFolder.fixtureClient(
            credentials = SavingCredentialsProvider(),
            httpClient = RefreshingHttpClient,
            metadataFetcher = { _, _ -> TextResponse(403, "") },
        )
        assertEquals(FrameSample.Unreachable, signedOut.sampleFrames("locked", count = 6, sizePx = 2, budget))

        withZipServer(frameZip("0001.png")) { zipUrl ->
            val large = temporaryFolder.fixtureClient(
                downloadClient = okhttp3.OkHttpClient(),
                metadataFetcher = { _, _ -> fixtureMetadata(framesJson("0001.png"), zipUrl) },
            )
            assertEquals(FrameSample.Unreadable, large.sampleFrames("large", count = 6, sizePx = 2, NetworkBudget(maxBytes = 16)))
        }
    }

    @Test
    fun `sampling downloads the 600 px archive without keeping it and reads a held archive without a request (ADR 0107)`() = runIo {
        fun metadata(post: String) = TextResponse(
            200,
            """{"ugoira_metadata":{"zip_urls":{"original":"https://example.test/big.zip","medium":"https://example.test/600.zip"},"frames":[{"file":"0001.png","delay":50}]}}""",
        )
        val budget = NetworkBudget(maxBytes = 1L shl 20)
        val freshDirectory = temporaryFolder.newFolder()
        val fresh = ScriptedMediaHost(frameZip("0001.png"))

        assertTrue(
            temporaryFolder.fixtureClient(freshDirectory, host = fresh, metadataFetcher = { post, _ -> metadata(post) })
                .sampleFrames("fresh", count = 2, sizePx = 2, budget) is FrameSample.Frames,
        )
        assertEquals(listOf("https://example.test/600.zip"), fresh.requests.map { it.url.toString() })
        assertEquals(emptyList<File>(), freshDirectory.spoolFiles())

        val damaged = ScriptedMediaHost(ByteArray(64) { 7 })
        assertTrue(
            temporaryFolder.fixtureClient(host = damaged, metadataFetcher = { post, _ -> metadata(post) })
                .sampleFrames("damaged", count = 2, sizePx = 2, budget) is FrameSample.Unreadable,
        )
        assertEquals(1, damaged.requests.size)

        val directory = temporaryFolder.newFolder()
        assertTrue(
            temporaryFolder.fixtureClient(directory, host = ScriptedMediaHost(frameZip("0001.png")), metadataFetcher = { post, _ -> metadata(post) })
                .warmArchive("held"),
        )
        val unreachable = ScriptedMediaHost(ByteArray(0)).apply { status = 500 }

        assertTrue(
            temporaryFolder.fixtureClient(directory, host = unreachable, metadataFetcher = { post, _ -> metadata(post) })
                .sampleFrames("held", count = 2, sizePx = 2, budget) is FrameSample.Frames,
        )
        assertEquals(0, unreachable.requests.size)
    }

    @Test
    fun `a failed warm reports false and leaves playback able to retry`() = runIo {
        val host = ScriptedMediaHost(frameZip("0001.png"))
        host.onRequest = { _, _ -> host.status = if (host.requests.size == 1) 404 else null }
        val client = temporaryFolder.fixtureClient(host = host)

        assertFalse(client.warmArchive("flaky"))
        assertEquals(1, host.requests.size)
        assertTrue(client.load("flaky", UgoiraSizeBucket.CARD).isSuccess)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `decoded playbacks past the cache's bytes evict the least recently used one`() = runIo {
        val client = sizedPlaybackClient(mapOf("a" to 2, "b" to 2, "c" to 2, "d" to 3), maxBytes = 2 * frameBytes(2) + frameBytes(2) / 2)
        client.load("a", UgoiraSizeBucket.CARD).getOrThrow()
        client.load("b", UgoiraSizeBucket.CARD).getOrThrow()
        assertNotNull(client.cached("a", UgoiraSizeBucket.CARD))

        client.load("c", UgoiraSizeBucket.CARD).getOrThrow()

        assertNotNull(client.cached("a", UgoiraSizeBucket.CARD))
        assertNull(client.cached("b", UgoiraSizeBucket.CARD))
        assertNotNull(client.cached("c", UgoiraSizeBucket.CARD))
        assertEquals(2 * frameBytes(2), client.cachedDecodedBytes())

        client.load("d", UgoiraSizeBucket.CARD).getOrThrow()

        assertNull(client.cached("a", UgoiraSizeBucket.CARD))
        assertNull(client.cached("c", UgoiraSizeBucket.CARD))
        assertNotNull(client.cached("d", UgoiraSizeBucket.CARD))
        assertEquals(frameBytes(3), client.cachedDecodedBytes())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a decoded playback larger than the whole cache plays without being kept or evicting others`() = runIo {
        val client = sizedPlaybackClient(mapOf("small" to 2, "large" to 8), maxBytes = frameBytes(8) - 1)
        client.load("small", UgoiraSizeBucket.CARD).getOrThrow()

        val large = client.load("large", UgoiraSizeBucket.CARD).getOrThrow()

        assertEquals(frameBytes(8), large.allocationBytes)
        assertNull(client.cached("large", UgoiraSizeBucket.CARD))
        assertNotNull(client.cached("small", UgoiraSizeBucket.CARD))
        assertEquals(frameBytes(2), client.cachedDecodedBytes())

        val fitting = sizedPlaybackClient(mapOf("large" to 8), maxBytes = frameBytes(8))
        fitting.load("large", UgoiraSizeBucket.CARD).getOrThrow()
        assertNotNull(fitting.cached("large", UgoiraSizeBucket.CARD))
    }

    private fun frameBytes(sidePx: Int): Long = sidePx.toLong() * sidePx * 4

    private fun sizedPlaybackClient(sides: Map<String, Int>, maxBytes: Long): PixivUgoiraClient {
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val archives = sides.mapValues { (_, side) -> buildZip(listOf(ZipPart("0001.png", pngFrame(sizePx = side)))) }
        host.onRequest = { request, _ -> host.bytes = archives.getValue(request.url.pathSegments.last().removeSuffix(".zip")) }
        return temporaryFolder.fixtureClient(
            host = host,
            metadataFetcher = { postId, _ -> fixtureMetadata("""[{"file":"0001.png","delay":50}]""", zipUrl = "https://example.test/$postId.zip") },
            decodedCacheMaxBytes = maxBytes,
        )
    }

    @Test
    fun `memory pressure drops decoded frames and playback recovers from the disk archive (ADR 0112)`() = runIo {
        val host = ScriptedMediaHost(frameZip("0001.png"))
        val client = temporaryFolder.fixtureClient(host = host)
        val playing = client.load("disk", UgoiraSizeBucket.CARD).getOrThrow()
        assertTrue(client.cachedDecodedBytes() > 0L)

        client.releaseMemoryCaches()

        assertEquals(0L, client.cachedDecodedBytes())
        assertEquals(null, client.cached("disk", UgoiraSizeBucket.CARD))
        assertFalse("A consumer still shows these frames", playing.frames.any { it.bitmap.isRecycled })
        assertTrue(client.load("disk", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(1, host.wholeRequests)
    }

    @Test
    fun `a load that shows no frame by the deadline fails without caching (ADR 0112)`() = runIo {
        val decodeStarted = CompletableDeferred<Unit>()
        val client = temporaryFolder.fixtureClient(
            decode = { _, _, _, _ ->
                decodeStarted.complete(Unit)
                awaitCancellation()
            },
            firstFrameDeadline = { decodeStarted.await() },
        )

        val result = client.load("timeout", UgoiraSizeBucket.CARD)

        assertTrue(decodeStarted.isCompleted)
        assertTrue(result.exceptionOrNull() is IOException)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("timed out"))
        assertNull(client.cached("timeout", UgoiraSizeBucket.CARD))
    }

    @Test
    fun `frames already playing outlive the loading deadline and finish decoding (ADR 0112)`() = runIo {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val deadlineStarted = CompletableDeferred<Unit>()
        val firstSeen = CompletableDeferred<Unit>()
        val deadlinePassed = CompletableDeferred<Unit>()
        val client = temporaryFolder.fixtureClient(
            decode = { _, _, _, publish ->
                deadlineStarted.await()
                publish(UgoiraPlayback(listOf(UgoiraFrame(bitmap, 50)), listOf(50, 50)))
                deadlinePassed.await()
                UgoiraPlayback(listOf(UgoiraFrame(bitmap, 50), UgoiraFrame(bitmap, 50)))
            },
            firstFrameDeadline = {
                deadlineStarted.complete(Unit)
                withContext(NonCancellable) {
                    firstSeen.await()
                    deadlinePassed.complete(Unit)
                }
            },
        )

        val updates = client.observeLoad("slow", UgoiraSizeBucket.CARD)
            .onEach { if (!it.getOrThrow().isComplete) firstSeen.complete(Unit) }
            .toList()

        assertEquals(listOf(1, 2), updates.map { it.getOrThrow().frames.size })
        assertTrue(updates.last().getOrThrow().isComplete)
        assertFalse(bitmap.isRecycled)
    }

    @Test
    fun `a fresh archive shows its first frame before its later entries are inflated (ADR 0230)`() = runIo {
        val firstSeen = CompletableDeferred<Unit>()
        val damaged = File(temporaryFolder.newFolder(), "damaged.zip").apply {
            writeBytes(frameZip("0001.png", "0002.png", layout = ZipLayout.SIZED_DEFLATED))
            damageEntryData(this, "0002.png")
        }
        val client = temporaryFolder.fixtureClient(
            frames = framesJson("0001.png", "0002.png"),
            host = ScriptedMediaHost(damaged.readBytes()),
            decode = { source, specs, bucket, publish ->
                decodeUgoiraFrames(source, specs, bucket, publish = { partial -> publish(partial); firstSeen.await() })
            },
        )

        val updates = client.observeLoad("fresh", UgoiraSizeBucket.VIEWER).onEach { firstSeen.complete(Unit) }.toList()

        assertEquals(1, updates.first().getOrThrow().frames.size)
        assertTrue(updates.last().isFailure)
    }

    @Test
    fun `a malformed frame entry is skipped and the rest still play (ADR 0112)`() = runIo {
        val client = temporaryFolder.fixtureClient(
            frames = """["junk",{"file":{"bad":true}},{"file":"0001.png","delay":50}]""",
        )

        assertTrue(client.load("skip", UgoiraSizeBucket.CARD).isSuccess)
    }

    @Test
    fun `transient metadata failures are retried, then the load gives up (ADR 0112)`() = runIo {
        val calls = AtomicInteger()
        val client = temporaryFolder.fixtureClient(metadataFetcher = { _, _ -> calls.incrementAndGet(); TextResponse(503, "") })

        assertTrue(client.load("retry", UgoiraSizeBucket.CARD).isFailure)
        assertTrue(calls.get() > 1)
    }

    @Test
    fun `a card whose frame list is held is refused once without a retry, then starts by itself once the hold lifts (ADR 0112)`() = runIo {
        val outages = HostOutageTracker().apply { record("https://app-api.pixiv.net/", HostOutageKind.RATE_LIMITED, holdMs = 300) }
        val asks = AtomicInteger()
        val client = temporaryFolder.fixtureClient(outages = outages, metadataFetcher = { _, _ ->
            asks.incrementAndGet()
            outages.ensureNotRateLimited("https://app-api.pixiv.net/v1/ugoira/metadata")
            fixtureMetadata(framesJson("0001.png"))
        })

        val results = client.observeLoad("held", UgoiraSizeBucket.CARD).toList()

        assertEquals(listOf("app-api.pixiv.net", null), results.map { it.exceptionOrNull()?.heldHost })
        assertTrue(results.last().getOrThrow().isComplete)
        assertEquals(2, asks.get())
    }

    @Test
    fun `a limit that cards meet stops their frame lists until it ends and leaves the source free, while the tagger's holds the source (ADR 0112)`() = runIo {
        val outages = HostOutageTracker()
        val answers = AtomicInteger()
        val pixiv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.responseHeaders.add("Retry-After", "1")
                exchange.sendResponseHeaders(if (answers.incrementAndGet() == 1) 429 else 503, -1)
                exchange.close()
            }
            start()
        }
        val toPixiv = OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${pixiv.address.port}/").build()) }
            .addInterceptor(RateLimitInterceptor(outages).beforeConnecting).addNetworkInterceptor(RateLimitInterceptor(outages)).build()
        val client = PixivUgoiraClient(
            FixedCredentialsProvider, UnusedHttpClient, archiveDirectory = temporaryFolder.newFolder(), downloadClient = toPixiv, outages = outages,
        )
        try {
            val held = client.observeLoad("card", UgoiraSizeBucket.CARD).first()
            val other = client.load("scrolled to", UgoiraSizeBucket.CARD)

            assertEquals(List(2) { "127.0.0.1" }, listOf(held, other).map { it.exceptionOrNull()?.heldHost })
            assertEquals(1, answers.get())
            assertEquals(emptyMap<String, RateLimit>(), outages.rateLimits())

            assertEquals(listOf("127.0.0.1", null), client.observeLoad("card", UgoiraSizeBucket.CARD).toList().map { it.exceptionOrNull()?.heldHost })

            answers.set(0)
            client.sampleFrames("tagged", 1, 64, NetworkBudget(1_024L))
            assertEquals(setOf("127.0.0.1"), outages.rateLimits().keys)
        } finally {
            pixiv.stop(0)
        }
    }

    @Test
    fun `the tagger's own 429 holds the source even while a card is asking for the same frame list (ADR 0301)`() = runIo {
        val outages = HostOutageTracker()
        val asked = CountDownLatch(1)
        val bothAsked = CountDownLatch(2)
        val threads = Executors.newCachedThreadPool()
        val pixiv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = threads
            createContext("/") { exchange ->
                asked.countDown()
                bothAsked.countDown()
                bothAsked.await(5, TimeUnit.SECONDS)
                exchange.sendResponseHeaders(429, -1)
                exchange.close()
            }
            start()
        }
        val toPixiv = OkHttpClient.Builder()
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${pixiv.address.port}/").build()) }
            .addInterceptor(RateLimitInterceptor(outages).beforeConnecting).addNetworkInterceptor(RateLimitInterceptor(outages)).build()
        val client = PixivUgoiraClient(
            FixedCredentialsProvider, UnusedHttpClient, archiveDirectory = temporaryFolder.newFolder(), downloadClient = toPixiv, outages = outages,
        )
        try {
            val card = async(Dispatchers.IO) { client.observeLoad("both", UgoiraSizeBucket.CARD).first() }
            assertTrue(asked.await(5, TimeUnit.SECONDS))
            client.sampleFrames("both", 1, 64, NetworkBudget(1_024L))

            assertTrue(card.await().isFailure)
            assertEquals(setOf("127.0.0.1"), outages.rateLimits().keys)
        } finally {
            pixiv.stop(0)
            threads.shutdownNow()
        }
    }

    @Test
    fun `a 429 for an archive holds its host when a warm-up meets it, not when a card on screen does (ADR 0301)`() = runIo {
        for (onScreen in listOf(true, false)) {
            val host = ScriptedMediaHost(ByteArray(0)).apply { status = 429 }
            val client = temporaryFolder.fixtureClient(host = host)
            if (onScreen) client.load("limited", UgoiraSizeBucket.CARD) else client.warmArchive("limited")
            assertTrue(host.requests.isNotEmpty())
            assertEquals("on screen: $onScreen", !onScreen, host.outages.rateLimits().isNotEmpty())
        }
    }

    @Test
    fun `offline archive survives disposable clearing and works without credentials`() = runIo {
        val original = temporaryFolder.fixtureClient()
        val offline = File(temporaryFolder.newFolder("offline"), "animation.zip")
        original.copyArchiveForOffline("pinned", offline)
        assertNotNull(readUgoiraFrameMetadata(offline))
        assertTrue(original.clearDisposableCache())
        val reopened = PixivUgoiraClient(
            credentialsProvider = CancellingCredentialsProvider(CancellationException("Network was reached")),
            httpClient = UnusedHttpClient,
            archiveDirectory = temporaryFolder.newFolder("empty-cache"),
            offlineArchiveLookup = { offline },
        )
        assertTrue(reopened.load("pinned", UgoiraSizeBucket.CARD).isSuccess)
        assertTrue(reopened.clearDisposableCache())
        assertTrue(offline.isFile)
        assertEquals(0L, reopened.disposableCacheBytes())
    }

    @Test
    fun `metadata requests retry an I-O failure and 5xx with growing waits but stop at a 429, archive requests leave 429, 5xx and transport failures to the spool, and both stop (ADR 0112)`() = runIo {
        val metadataAt = mutableListOf<Long>()
        val zipAt = mutableListOf<Long>()
        val metadataAnswers = ArrayDeque(listOf<() -> TextResponse>({ throw IOException("reset") }, { TextResponse(503, "") }))
        val zipStatuses = listOf(429, 503)
        val host = ScriptedMediaHost(frameZip("0001.png"))
        host.onRequest = { _, _ ->
            zipAt += System.nanoTime()
            host.status = zipStatuses.getOrNull(zipAt.size - 1)
        }
        val client = temporaryFolder.fixtureClient(host = host, metadataFetcher = { _, _ ->
            metadataAt += System.nanoTime()
            metadataAnswers.removeFirstOrNull()?.invoke() ?: fixtureMetadata(framesJson("0001.png"))
        })

        assertTrue(client.load("retried", UgoiraSizeBucket.CARD).isSuccess)
        assertEquals(3, metadataAt.size)
        val metadataWaits = metadataAt.zipWithNext { earlier, later -> (later - earlier) / 1_000_000 }
        assertTrue("Each retry waits, and longer than the last: $metadataWaits", metadataWaits[0] >= 50 && metadataWaits[1] > metadataWaits[0])
        assertEquals(3, zipAt.size)
        val zipWaits = zipAt.zipWithNext { earlier, later -> (later - earlier) / 1_000_000 }
        assertTrue("The spool waits out a 429 before its next try: $zipWaits", zipWaits[0] >= 50)

        var limitedAsks = 0
        val limited = temporaryFolder.fixtureClient(host = ScriptedMediaHost(frameZip("0001.png")), metadataFetcher = { _, _ -> limitedAsks += 1; TextResponse(429, "") })
        assertTrue(limited.load("limited", UgoiraSizeBucket.CARD).isFailure)
        assertEquals(1, limitedAsks)

        val failing = ScriptedMediaHost(ByteArray(0)).apply { status = 500 }
        assertTrue(temporaryFolder.fixtureClient(host = failing).load("down", UgoiraSizeBucket.CARD).isFailure)
        assertEquals("The spool alone retries a failing archive, four tries in all", SpoolPolicy().maxFailures + 1, failing.requests.size)

        val dropping = ScriptedMediaHost(frameZip("0001.png")).apply { truncateAt = DROPPED_AFTER_BYTES }
        assertTrue(temporaryFolder.fixtureClient(host = dropping).load("dropped", UgoiraSizeBucket.CARD).isFailure)
        assertEquals("The spool alone retries a dropping archive, four tries in all", SpoolPolicy().maxFailures + 1, dropping.requests.size)
    }

    @Test
    fun `the frame list's first 401 or 403 refreshes the token and a second one fails, while a refused archive fails at once (ADR 0112)`() = runIo {
        for (status in listOf(401, 403)) {
            val tokens = mutableListOf<String>()
            fun client(host: ScriptedMediaHost, answer: (Int) -> TextResponse) = temporaryFolder.fixtureClient(
                credentials = SavingCredentialsProvider(),
                httpClient = RefreshingHttpClient,
                host = host,
                metadataFetcher = { _, token ->
                    tokens += token
                    answer(tokens.size)
                },
            )

            val recovering = client(ScriptedMediaHost(frameZip("0001.png"))) { call ->
                if (call == 1) TextResponse(status, "") else fixtureMetadata(framesJson("0001.png"))
            }
            assertTrue(recovering.load("auth-$status", UgoiraSizeBucket.CARD).isSuccess)
            assertEquals(listOf("access", "fresh"), tokens)

            tokens.clear()
            val signedOut = client(ScriptedMediaHost(ByteArray(0))) { TextResponse(status, "") }
            assertTrue(signedOut.load("auth-refused-$status", UgoiraSizeBucket.CARD).isFailure)
            assertEquals(2, tokens.size)

            val refused = ScriptedMediaHost(ByteArray(0)).apply { this.status = status }
            val failure = temporaryFolder.fixtureClient(host = refused).load("refused-$status", UgoiraSizeBucket.CARD).exceptionOrNull()
            assertTrue(failure is IOException && failure !is MediaRefused)
            assertEquals(1, refused.requests.size)
        }
    }

    @Test
    fun `a moved archive is asked for again at its new address, and a gone one still fails (ADR 0112)`() = runIo {
        fun movedHost() = ScriptedMediaHost(frameZip("0001.png")).apply {
            statusFor = { request -> 404.takeIf { request.url.encodedPath == "/old.zip" } }
        }
        fun listedAt(zip: String) = fixtureMetadata(framesJson("0001.png"), "https://example.test/$zip.zip").body
        val fetches = AtomicInteger()
        fun client(host: ScriptedMediaHost, cache: PixivUgoiraMetadataCache, zip: String = "new") = temporaryFolder.fixtureClient(
            host = host,
            metadataCache = cache,
            metadataFetcher = { _, _ -> fetches.incrementAndGet(); fixtureMetadata(framesJson("0001.png"), "https://example.test/$zip.zip") },
        )

        val playing = movedHost()
        val held = PixivUgoiraMetadataCache().apply { put("moved", listedAt("old")) }
        assertTrue(client(playing, held).load("moved", UgoiraSizeBucket.VIEWER).isSuccess)
        assertEquals(listOf("/old.zip", "/new.zip"), playing.requests.map { it.url.encodedPath }.distinct())
        assertEquals(listedAt("new"), held.get("moved"))

        val sampling = movedHost()
        val sample = client(sampling, PixivUgoiraMetadataCache().apply { put("sampled", listedAt("old")) })
            .sampleFrames("sampled", count = 1, sizePx = 2, NetworkBudget(maxBytes = 1_000_000))
        assertTrue(sample is FrameSample.Frames)
        assertEquals(listOf("/old.zip", "/new.zip"), sampling.requests.map { it.url.encodedPath }.distinct())

        fetches.set(0)
        val gone = client(movedHost(), PixivUgoiraMetadataCache(), zip = "old").load("gone", UgoiraSizeBucket.VIEWER)
        assertTrue(gone.exceptionOrNull() is MediaRefused)
        assertEquals(2, fetches.get())
    }

    @Test
    fun `callers racing on a moved archive all end at the new address (ADR 0112)`() = runIo {
        val random = kotlin.random.Random(1069)
        repeat(8) { round ->
            val host = ScriptedMediaHost(frameZip("0001.png")).apply {
                statusFor = { request -> 404.takeIf { request.url.encodedPath == "/old.zip" } }
            }
            val cache = PixivUgoiraMetadataCache().apply {
                put("raced", fixtureMetadata(framesJson("0001.png"), "https://example.test/old.zip").body)
            }
            val client = temporaryFolder.fixtureClient(
                host = host,
                metadataCache = cache,
                metadataFetcher = { _, _ -> fixtureMetadata(framesJson("0001.png"), "https://example.test/new.zip") },
            )
            val outcomes = List(6) { index ->
                val pause = random.nextLong(0, 20)
                async {
                    delay(pause)
                    when (index % 3) {
                        0 -> client.load("raced", UgoiraSizeBucket.entries[random.nextInt(2)]).isSuccess
                        1 -> client.warmArchive("raced")
                        else -> client.sampleFrames("raced", count = 1, sizePx = 2, NetworkBudget(maxBytes = 1_000_000)) is FrameSample.Frames
                    }
                }
            }.awaitAll()

            assertEquals("round $round", List(6) { true }, outcomes)
            assertTrue(cache.get("raced").orEmpty().contains("new.zip"))
        }
    }

    @Test
    fun `a fresh archive needs no sign-in when the frame list is held`() = runIo {
        val signInNeeded = CancellationException("The archive must not ask for credentials")
        fun client(post: String) = temporaryFolder.fixtureClient(
            credentials = CancellingCredentialsProvider(signInNeeded),
            host = ScriptedMediaHost(frameZip("0001.png")),
            metadataCache = heldMetadata(post),
        )

        assertTrue(client("held-load").load("held-load", UgoiraSizeBucket.CARD).isSuccess)
        val sample = client("held-sample").sampleFrames("held-sample", count = 1, sizePx = 2, NetworkBudget(maxBytes = 1_000_000))
        assertTrue(sample is FrameSample.Frames)
    }

    @Test
    fun `every try at one post's archive spends the same sampling budget (ADR 0107)`() = runTest {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/a.zip") { exchange ->
                requests.incrementAndGet()
                exchange.sendResponseHeaders(200, 100)
                exchange.responseBody.write(ByteArray(40))
                exchange.responseBody.flush()
                exchange.close()
            }
            start()
        }
        try {
            val client = PixivUgoiraClient(
                credentialsProvider = FixedCredentialsProvider,
                httpClient = UnusedHttpClient,
                archiveDirectory = temporaryFolder.newFolder(),
                metadataFetcher = { _, _ ->
                    TextResponse(200, """{"ugoira_metadata":{"zip_urls":{"medium":"http://127.0.0.1:${server.address.port}/a.zip"},"frames":[{"file":"0001.png","delay":50}]}}""")
                },
            )

            assertEquals(FrameSample.Unreadable, client.sampleFrames("budgeted", count = 2, sizePx = 2, NetworkBudget(maxBytes = 60)))
            assertEquals(2, requests.get())
        } finally {
            server.stop(0)
        }
    }

    private inline fun withZipServer(bytes: ByteArray, block: (zipUrl: String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/a.zip") { exchange ->
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
                exchange.close()
            }
            start()
        }
        try {
            block("http://127.0.0.1:${server.address.port}/a.zip")
        } finally {
            server.stop(0)
        }
    }
}

private const val DROPPED_AFTER_BYTES = 10
