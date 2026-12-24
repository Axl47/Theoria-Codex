@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.theoriacodex.app.media.MediaNetworkOwner
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = VideoTransfersTest.Host::class)
class VideoTransfersTest {
    class Host : Application(), MediaNetworkOwner {
        val metering = MutableStateFlow(false)
        private val updates = Channel<Boolean>(Channel.UNLIMITED)
        override val mediaNetworkMeteredChanges = flow {
            metering.collect {
                emit(it)
                updates.send(it)
            }
        }

        suspend fun awaitNetworkUpdate() = withTimeout(2_000) {
            while (updates.receive() != metering.value) continue
        }

        override val mediaNetworkMetered get() = metering.value
        val probes = AtomicInteger()
        val checked = CountDownLatch(1)
        var fresh: Boolean? = true
        override val videoPrefetchAllowed: Boolean get() {
            probes.incrementAndGet()
            val allowed = fresh == true && !mediaNetworkMetered
            checked.countDown()
            return allowed
        }
    }

    private val host = RuntimeEnvironment.getApplication() as Host
    private val movie = host.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val server = StreamFixtureServer(
        mapOf(
            "/clip.mov" to FixtureRoute.Body(movie),
            "/redirect.mov" to FixtureRoute.Redirect("/clip.mov"),
            "/stalled.mov" to FixtureRoute.Stall,
        ),
        keepAlive = true,
    )
    private val clip = VideoPlaybackRequest("${server.base}/clip.mov", STREAM_FIXTURE_HEADERS)
    private val started = CountDownLatch(1)
    private val resume = CountDownLatch(1)
    private val starts = AtomicInteger()
    private var hold = 1
    private var refuse = false
    private val replaced = CountDownLatch(1)
    private lateinit var held: Call
    private val video = VideoPlaybackInfrastructure(host, OkHttpClient.Builder().addInterceptor { chain ->
        if (starts.incrementAndGet() == hold) {
            held = chain.call()
            started.countDown()
            resume.await(4, TimeUnit.SECONDS)
            if (refuse) return@addInterceptor chain.proceed(chain.request().newBuilder().removeHeader("Range").build())
        } else if (::held.isInitialized && held.isCanceled()) {
            replaced.countDown()
        }
        chain.proceed(chain.request())
    }.addNetworkInterceptor { chain ->
        chain.proceed(chain.request()).also { if (it.isRedirect) host.fresh = false }
    }.build())

    @After fun stop() {
        resume.countDown()
        video.onViewerStreamAcquired()
        server.close()
    }

    @Test fun `a head and another prefetch share the original key before the cache is locked`() {
        video.prefetchFirstScreen(listOf(clip))
        awaitCall()
        val equivalent = clip.copy(headers = clip.headers.mapKeys { it.key.lowercase() })
        runBlocking { video.prefetch(equivalent, waitForWriters = false) }
        assertEquals(1, starts.get())
    }

    @Test fun `queued predictions share credentials and playback registers before the cache probe`() = runTest {
        val starts = mutableListOf<Map<String, String>>()
        val transfers = VideoTransfers(backgroundScope, { true }, emptyFlow()) { work ->
            starts += work.request.headers
            awaitCancellation()
        }
        val original = linkedMapOf("Authorization" to "A", "Accept" to "*/*")
        val first = clip.copy(headers = original)
        val same = clip.copy(headers = mapOf("accept" to "*/*", "authorization" to "A"))
        val other = clip.copy(headers = mapOf("Authorization" to "B"))
        transfers.predict(listOf(first))
        original.clear()
        val feed = FeedVideoWindow(transfers)
        feed.visible(listOf(same, other, clip))
        transfers.open(clip.transferKey, atStart = true)
        feed.show()
        testScheduler.runCurrent()
        assertEquals(listOf("A", "B"), starts.map { it["Authorization"] })
        val adopted = checkNotNull(transfers.open(same.transferKey, atStart = true))
        assertTrue(transfers.open(same.transferKey, atStart = true) == null)
        feed.hide()
        adopted.closeByAdopter()
        transfers.close(same.transferKey)
        transfers.close(same.transferKey)
        transfers.close(clip.transferKey)
    }

    @Test fun `Viewer cancels a press blocked before its response`() {
        video.feedWindow().show()
        checkNotNull(video.captureFeedPress())(clip)
        awaitCall()
        video.onViewerStreamAcquired()
        assertTrue(held.isCanceled())
    }

    @Test fun `a paused reader is revoked while the next read is blocked (ADR 0275)`() {
        video.feedWindow().show()
        val gate = CountDownLatch(1)
        val sent = CountDownLatch(1)
        val route = FixtureRoute.GatedTail(movie, 8192, sent, gate)
        StreamFixtureServer(mapOf("/clip.mov" to route)).use { slow ->
            val url = "${slow.base}/clip.mov"
            val source = video.playbackDataSourceFactory(clip.copy(location = url), boundedLocks = true).createDataSource()
            resume.countDown()
            try {
                source.open(spec(clip.copy(location = url), 0, 65536))
                assertTrue(sent.await(2, TimeUnit.SECONDS))
                val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (video.activeIdleDrainCount() == 0 && System.nanoTime() < limit) Thread.yield()
                assertEquals(1, video.activeIdleDrainCount())
                assertEquals(1, host.probes.get())
                host.metering.value = true
                val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
                while (!held.isCanceled() && System.nanoTime() < until) Thread.yield()
                assertTrue(held.isCanceled())
            } finally {
                gate.countDown()
                source.close()
            }
        }
    }

    @Test fun `a fresh denial prevents borrowing while the callback still allows it (ADR 0275)`() {
        video.feedWindow().show()
        resume.countDown()
        host.fresh = null
        val source = video.playbackDataSourceFactory(clip, boundedLocks = true).createDataSource()
        try {
            source.open(spec(clip, 0, 65536))
            assertTrue(host.checked.await(2, TimeUnit.SECONDS))
            assertFalse(host.mediaNetworkMetered)
            assertEquals(0, video.activeIdleDrainCount())
            assertEquals(1, source.read(ByteArray(1), 0, 1))
            assertFalse(held.isCanceled())
        } finally {
            source.close()
        }
    }

    @Test fun `a speculative dispatch after a metering change never reaches the network (ADR 0275)`() {
        host.metering.value = true
        resume.countDown()
        runBlocking { host.awaitNetworkUpdate() }
        video.feedWindow().apply { show(); visible(listOf(clip)) }
        runBlocking { withTimeout(2_000) { while (video.activeEarlySpeculativeCount() > 0) delay(1) } }
        assertEquals(0, starts.get())
    }

    @Test fun `a seek into a busy tail cancels the writer before replacement`() {
        hold = 2
        video.prefetchFirstScreen(listOf(clip), maxBytes = 65536L)
        awaitCall()
        read(movie.size - 4096)
        assertEquals(0L, replaced.count)
    }

    @Test fun `a lookahead holding a hole cannot delay playback`() {
        video.feedWindow().apply { show(); adjacent(listOf(clip)) }
        awaitCall()
        val elapsed = read(0)
        assertTrue("waited $elapsed ms", elapsed < 750)
        assertTrue(held.isCanceled())
    }

    @Test fun `a stalled adopted head falls back within one deadline`() {
        video.prefetchFirstScreen(listOf(clip))
        awaitCall()
        val elapsed = read(0)
        assertTrue("waited $elapsed ms", elapsed in 1100..2000)
        assertTrue(held.isCanceled())
    }

    @Test fun `a refused head is cancelled before the replacement GET (ADR 0275)`() {
        refuse = true
        video.prefetchFirstScreen(listOf(clip), maxBytes = 65536L)
        awaitCall()
        val release = kotlin.concurrent.thread {
            val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!video.isEarlyHeadAdopted(clip) && System.nanoTime() < until) Thread.yield()
            resume.countDown()
        }
        read(0)
        release.join()
        assertEquals(2, starts.get())
        assertEquals(0L, replaced.count)
    }

    @Test fun `expiry after headers is a load error and cannot splice a new body (ADR 0275)`() {
        val sent = CountDownLatch(1)
        val route = FixtureRoute.GatedTail(movie, 0, sent, resume)
        val cache = SimpleCache(File(host.cacheDir, "deadline"), NoOpCacheEvictor(), StandaloneDatabaseProvider(host))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var now = 0L
        val transfers = VideoTransfers(scope, { true }, emptyFlow(), now = { now }) { work ->
            checkNotNull(work.head).fetchAndCommit(OkHttpClient(), cache, {}, VideoHostConnections())
            ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
        }
        StreamFixtureServer(mapOf("/clip.mov" to route)).use { slow ->
            val request = clip.copy(location = "${slow.base}/clip.mov")
            try {
                transfers.predict(listOf(request))
                assertTrue(sent.await(3, TimeUnit.SECONDS))
                val head = checkNotNull(transfers.open(request.transferKey, atStart = true))
                assertTrue(head.awaitHeaders())
                now = 1_201_000_000L
                assertThrows(IOException::class.java) { head.readAt(InFlightVideoHead.Cursor(), ByteArray(1), 0, 1) }
                assertEquals(1, slow.requests.size)
                head.closeByAdopter()
                transfers.close(request.transferKey)
            } finally {
                resume.countDown()
                scope.cancel()
                cache.release()
            }
        }
    }

    @Test fun `a stale press cannot cross either Viewer gate or restart when both clear`() {
        val feed = video.feedWindow()
        feed.show()
        val press = checkNotNull(video.captureFeedPress())
        video.viewerCovering(true)
        video.onViewerStreamAcquired()
        video.onViewerStreamReleased(1)
        assertTrue(video.captureFeedPress() == null)
        video.onViewerStreamReleased(0)
        assertTrue(video.captureFeedPress() == null)
        video.viewerCovering(false)
        press(clip)
        assertEquals(0, video.activeEarlySpeculativeCount())
        checkNotNull(video.captureFeedPress())(clip)
        awaitCall()
        assertFalse(held.isCanceled())
    }

    @Test fun `Viewer neighbours can prefetch on mobile data and survive a network change`() = runBlocking {
        host.metering.value = true
        host.awaitNetworkUpdate()
        val loading = async(start = CoroutineStart.UNDISPATCHED) { video.prefetch(clip) }
        try {
            awaitCall()
            host.metering.value = false
            host.awaitNetworkUpdate()
            assertFalse(held.isCanceled())
        } finally {
            resume.countDown()
        }
        val result = loading.await()
        assertEquals(ViewerPrefetchOutcome.WARMED, result.outcome)
        assertEquals(movie.size.toLong(), result.bytesCached)
    }

    @Test fun `a second Viewer prefetch waits for the writer and reports the cached bytes`() = runBlocking {
        val first = async(start = CoroutineStart.UNDISPATCHED) { video.prefetch(clip) }
        awaitCall()
        val second = async(start = CoroutineStart.UNDISPATCHED) { video.prefetch(clip) }
        resume.countDown()
        assertEquals(ViewerPrefetchOutcome.WARMED, first.await().outcome)
        assertEquals(first.await(), second.await())
        assertEquals(1, starts.get())
    }

    @Test fun `the feed window stays off on a metered network through later scrolls and Viewer visits`() = runTest {
        val metered = MutableStateFlow(true)
        val transfers = VideoTransfers(backgroundScope, { true }, metered) { ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED) }
        val grid = FeedVideoWindow(transfers)
        val next = clip.copy(location = "${server.base}/next.mov")
        testScheduler.runCurrent()
        grid.show()
        grid.visible(listOf(clip))
        assertFalse(transfers.window.value.enabled)
        metered.value = false
        testScheduler.runCurrent()
        assertTrue(transfers.window.value.enabled)
        metered.value = true
        testScheduler.runCurrent()
        grid.adjacent(listOf(next))
        grid.visible(listOf(clip, next))
        transfers.viewer(route = true)
        transfers.viewer(route = false)
        assertFalse(transfers.window.value.enabled)
        assertEquals(listOf(next), transfers.window.value.requests)
        metered.value = false
        testScheduler.runCurrent()
        assertTrue(transfers.window.value.enabled)
    }

    @Test fun `adjacent updates and changes to other cards do not retry a refused visible head`() = runTest {
        var attempts = 0
        val transfers = VideoTransfers(backgroundScope, { true }, emptyFlow()) { work ->
            if (work.request == clip) attempts++
            ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
        }
        val grid = FeedVideoWindow(transfers)
        grid.show()
        grid.visible(listOf(clip))
        testScheduler.runCurrent()
        repeat(5) { i ->
            grid.adjacent(listOf(clip.copy(location = "${server.base}/$i.mov")))
            testScheduler.runCurrent()
        }
        grid.visible(listOf(clip, clip.copy(location = "${server.base}/next.mov")))
        testScheduler.runCurrent()
        assertEquals(1, attempts)
        transfers.viewer(route = true)
        transfers.viewer(playing = true)
        transfers.viewer(route = false)
        testScheduler.runCurrent()
        assertEquals(1, attempts)
        transfers.viewer(playing = false)
        testScheduler.runCurrent()
        assertEquals(2, attempts)
    }

    @Test fun `a denied manifest warm-up can resume in the same window when Wi-Fi returns`() = runBlocking {
        host.fresh = false
        val window = video.feedWindow()
        window.show()
        window.adjacent(listOf(clip.copy(cache = false), clip.copy(location = "${server.base}/second.mov")))
        assertTrue(host.checked.await(2, TimeUnit.SECONDS))
        withTimeout(2_000) { while (host.probes.get() < 2 || video.activeEarlySpeculativeCount() > 0) delay(1) }
        host.metering.value = true
        host.awaitNetworkUpdate()
        host.fresh = true
        host.metering.value = false
        host.awaitNetworkUpdate()
        awaitCall()
        assertEquals("bytes=0-0", held.request().header("Range"))
    }

    @Test fun `cancelling the requesting Viewer job cancels its warm-up call`() = runBlocking {
        val requester = launch(start = CoroutineStart.UNDISPATCHED) {
            video.warmViewerConnection(clip.copy(cache = false))
            awaitCancellation()
        }
        awaitCall()
        requester.cancelAndJoin()
        assertTrue(held.isCanceled())
    }

    @Test fun `a recycled player finishing its close cannot drop the next Viewer warm-up`() = runBlocking {
        val streamed = clip.copy(cache = false)
        val previous = video.playbackDataSourceFactory(streamed).createDataSource()
        resume.countDown()
        previous.open(DataSpec(android.net.Uri.parse(streamed.location)))
        val warm = async(start = CoroutineStart.UNDISPATCHED) { video.warmViewerConnection(streamed) }
        previous.close()
        warm.await()
        assertEquals(listOf(null, "bytes=0-0"), server.ranges.toList())
    }

    @Test fun `a late loop from a recycled Viewer cannot reclaim playback`() {
        val streamed = clip.copy(cache = false)
        val pool = video.viewerVideoPlayerPool
        val lease = pool.acquire(streamed)
        val late = video.playbackDataSourceFactory(streamed, viewerLease = lease).createDataSource()
        pool.recycle(lease)
        try {
            assertThrows(java.io.InterruptedIOException::class.java) {
                late.open(DataSpec(android.net.Uri.parse(streamed.location)))
            }
        } finally {
            late.close()
        }
    }

    @Test fun `immediate playback cannot cancel a completed warm-up`() = runBlocking {
        val streamed = clip.copy(cache = false)
        val next = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            video.warmViewerConnection(streamed)
            val reader = video.playbackDataSourceFactory(streamed).createDataSource()
            try {
                reader.open(DataSpec.Builder().setUri(streamed.location).setLength(1L).build())
                assertEquals(1, reader.read(ByteArray(1), 0, 1))
            } finally {
                reader.close()
            }
        }
        awaitCall()
        resume.countDown()
        next.await()
        assertFalse(held.isCanceled())
        assertEquals(1, server.connections.get())
    }

    @Test fun `denying a warm redirect leaves the origin eligible for a new request`() = runBlocking {
        resume.countDown()
        video.warmViewerConnection(clip.copy(location = "${server.base}/redirect.mov"))
        assertEquals(listOf("/redirect.mov"), server.paths())
        host.fresh = true
        video.warmViewerConnection(clip)
        assertEquals(listOf("/redirect.mov", "/clip.mov"), server.paths())
    }

    @Test fun `next-row warm-ups take no permit and leave no repeat window, so other warm-ups still go out (ADR 0311)`() = runBlocking {
        hold = 0
        val held = CountDownLatch(2)
        val warmer = VideoConnectionWarmer(OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().header("Next-Row") != null) {
                held.countDown()
                resume.await(4, TimeUnit.SECONDS)
            }
            chain.proceed(chain.request())
        }.build())
        val row = List(2) {
            async(start = CoroutineStart.UNDISPATCHED) {
                warmer.warm(clip.location, clip.headers + ("Next-Row" to "$it"), rateLimited = false)
            }
        }
        assertTrue(held.await(3, TimeUnit.SECONDS))

        assertTrue(warmer.warm(clip.location, clip.headers))
        assertFalse(warmer.warm(clip.location, clip.headers))

        resume.countDown()
        assertEquals(listOf(true, true), row.awaitAll())
    }

    @Test fun `a next-row warm-up asks for one byte each time and stores nothing (ADR 0311)`() = runBlocking {
        hold = 0
        val keepsLookaheadBusy = clip.copy(location = "${server.base}/stalled.mov")
        val nextRow = clip.copy(headers = clip.headers + ("Next-Row" to "1"))
        video.feedWindow().run {
            show()
            adjacent(listOf(keepsLookaheadBusy, nextRow))
        }
        assertTrue(video.transfers.warmNextRow(nextRow))
        assertTrue(video.transfers.warmNextRow(nextRow))

        assertEquals(listOf("bytes=0-0", "bytes=0-0"), server.receivedHeaders.filter { "next-row" in it }.map { it["range"] })
        assertEquals(0L, video.cachedBytes(nextRow.location, nextRow.headers))
    }

    private fun awaitCall() = assertTrue(started.await(3, TimeUnit.SECONDS))

    private fun spec(request: VideoPlaybackRequest, offset: Int, length: Long) = DataSpec.Builder()
        .setUri(request.location).setKey(videoCacheKey(request.location, request.headers))
        .setPosition(offset.toLong()).setLength(length).build()

    private fun read(offset: Int): Long {
        val source = video.playbackDataSourceFactory(clip, boundedLocks = true).createDataSource()
        val start = System.nanoTime()
        try {
            source.open(spec(clip, offset, 4096))
            val bytes = ByteArray(4096)
            var read = 0
            while (read < bytes.size) {
                val n = source.read(bytes, read, bytes.size - read)
                check(n > 0)
                read += n
            }
            assertTrue(bytes.contentEquals(movie.copyOfRange(offset, offset + bytes.size)))
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        } finally {
            source.close()
        }
    }
}
