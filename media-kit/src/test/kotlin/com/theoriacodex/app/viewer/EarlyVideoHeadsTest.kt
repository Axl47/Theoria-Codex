@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaResponse
import com.theoriacodex.app.diagnostics.MediaStartListener
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.SniffingDataSource
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class EarlyVideoHeadsTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val multiChunkClip = ByteArray(VIDEO_CACHE_CHUNK_BYTES.toInt() + 512 * 1024) { ((it * 31) xor (it ushr 8)).toByte() }
    private val servers = mutableListOf<StreamFixtureServer>()
    private val infrastructure = VideoPlaybackInfrastructure(application, OkHttpClient())

    @Before
    fun unmetered() {
        setMetered(false)
    }

    @After
    fun cleanUp() {
        infrastructure.cancelFirstScreenPrefetch()
        infrastructure.feedPreviewPlayerPool.stopForViewer()
        servers.forEach(StreamFixtureServer::close)
    }

    @Test
    fun `a complete 200 head needs no second request and sends the same headers as playback and lookahead (ADR 0273)`() {
        val server = server(mapOf("/small.mp4" to FixtureRoute.NoRanges(movie)))
        val request = VideoPlaybackRequest("${server.base}/small.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(request))
        until { cached(request) == movie.size.toLong() }
        assertTrue(movie.contentEquals(readFullyThroughCache(request, boundedLocks = true)))
        val received = server.receivedHeaders.single()
        assertEquals("1", received["icy-metadata"])
        assertEquals("identity", received["accept-encoding"])
        assertTrue(movie.contentEquals(readFullyThroughCache(request.copy(location = request.location + "?play"), boundedLocks = true)))
        runBlocking { infrastructure.prefetch(request.copy(location = request.location + "?look"), FIRST_SCREEN_HEAD_BYTES) }
        assertEquals(listOf(received, received, received), server.receivedHeaders.toList())
    }

    @Test
    fun `partial heads are reused without a validator (ADR 0273)`() {
        val server = server(mapOf("/plain.mp4" to FixtureRoute.Body(multiChunkClip)))
        val request = VideoPlaybackRequest("${server.base}/plain.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(request))
        until { server.requests.isNotEmpty() && infrastructure.activeEarlySpeculativeCount() == 0 }
        runBlocking { infrastructure.prefetch(request, FIRST_SCREEN_HEAD_BYTES) }
        assertEquals(FIRST_SCREEN_HEAD_BYTES, cached(request))
        assertEquals(1, server.ranges.size)
        assertTrue(multiChunkClip.contentEquals(readFullyThroughCache(request, boundedLocks = true)))
        assertTrue(server.ranges[1]?.startsWith("bytes=$FIRST_SCREEN_HEAD_BYTES-") == true)
    }

    @Test
    fun `early first-screen head caches into shared cache and reuses its connection (ADR 0269)`() {
        val server = server(mapOf("/trailing.mov" to FixtureRoute.Body(movie)))
        val clip = VideoPlaybackRequest("${server.base}/trailing.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        infrastructure.prefetchFirstScreen(listOf(clip))
        until { cached(clip) == movie.size.toLong() }

        val pool = infrastructure.feedPreviewPlayerPool
        val lease = pool.acquire(clip.location, clip.headers, paced = false, mime = clip.mime)
        lease.player.playWhenReady = true
        until { lease.player.playbackState == Player.STATE_READY }
        pool.recycle(lease, retainBinding = true)
        pool.stopForViewer()
        until { MediaTimings.log.snapshot().lastOrNull()?.event?.surface == MediaSurface.FEED }

        assertEquals(MediaStartPath.PREFETCH, MediaTimings.log.snapshot().last().event.path)
        assertEquals(1, server.connections.get())
    }

    @Test
    fun `playback opening mid-connect adopts the in-flight head and continues past the head on the same connection (ADR 0269)`() {
        val slowGate = CountDownLatch(1)
        val largeGate = CountDownLatch(1)
        val feedLargeGate = CountDownLatch(1)
        val server = server(
            mapOf(
                "/slow.mov" to FixtureRoute.Gated(movie, slowGate),
                "/large.mp4" to FixtureRoute.Gated(multiChunkClip, largeGate),
                "/feed-large.mp4" to FixtureRoute.Gated(multiChunkClip, feedLargeGate),
            ),
        )
        val clip = VideoPlaybackRequest("${server.base}/slow.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        infrastructure.prefetchFirstScreen(listOf(clip))
        until { server.requests.size == 1 }

        val pool = infrastructure.feedPreviewPlayerPool
        val lease = pool.acquire(clip.location, clip.headers, paced = false, mime = clip.mime)
        lease.player.playWhenReady = true
        until { infrastructure.isEarlyHeadAdopted(clip) }
        slowGate.countDown()
        until { lease.player.playbackState == Player.STATE_READY }
        pool.recycle(lease, retainBinding = true)
        pool.stopForViewer()
        until { MediaTimings.log.snapshot().lastOrNull()?.event?.surface == MediaSurface.FEED }

        assertEquals(1, server.ranges.count { it == null || it.startsWith("bytes=0-") })
        assertEquals(MediaStartPath.JOINED, MediaTimings.log.snapshot().last().event.path)

        val large = VideoPlaybackRequest("${server.base}/large.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(large))
        until { server.requests.any { it.path == "/large.mp4" } }
        val connectionsForLarge = server.connections.get()

        var bytes = ByteArray(0)
        var readerError: Throwable? = null
        val reader = thread {
            try {
                bytes = readFullyThroughCache(large, boundedLocks = false)
            } catch (error: Throwable) {
                readerError = error
            }
        }
        until { infrastructure.isEarlyHeadAdopted(large) }
        largeGate.countDown()
        reader.join(8_000L)
        readerError?.let { throw it }

        assertEquals(connectionsForLarge, server.connections.get())
        assertEquals(multiChunkClip.size, bytes.size)
        assertTrue(bytes.contentEquals(multiChunkClip))
        assertEquals(multiChunkClip.size.toLong(), cached(large))
        assertTrue(server.ranges.any { it == "bytes=$FIRST_SCREEN_HEAD_BYTES-" })

        val feedLarge = VideoPlaybackRequest("${server.base}/feed-large.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(feedLarge))
        until { server.requests.any { it.path == "/feed-large.mp4" } }
        val connectionsForFeedLarge = server.connections.get()

        var feedBytes = ByteArray(0)
        var feedError: Throwable? = null
        val feedReader = thread {
            try {
                feedBytes = readFullyThroughCache(feedLarge, boundedLocks = true)
            } catch (error: Throwable) {
                feedError = error
            }
        }
        until { infrastructure.isEarlyHeadAdopted(feedLarge) }
        feedLargeGate.countDown()
        feedReader.join(8_000L)
        feedError?.let { throw it }

        assertEquals(connectionsForFeedLarge, server.connections.get())
        assertEquals(multiChunkClip.size, feedBytes.size)
        assertTrue(feedBytes.contentEquals(multiChunkClip))
        assertEquals(multiChunkClip.size.toLong(), cached(feedLarge))
        val continuationEnd = FIRST_SCREEN_HEAD_BYTES * 2 - 1
        assertTrue(server.ranges.any { it == "bytes=$FIRST_SCREEN_HEAD_BYTES-$continuationEnd" })
    }

    @Test
    fun `a partly buffered head stays joined and only its continuation counts as network (ADR 0274)`() {
        val prefix = CountDownLatch(1)
        val tail = CountDownLatch(1)
        val server = server(mapOf("/joined.mp4" to FixtureRoute.GatedTail(multiChunkClip, 8192, prefix, tail)))
        val request = VideoPlaybackRequest("${server.base}/joined.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(request))
        assertTrue(prefix.await(5, TimeUnit.SECONDS))
        val player = infrastructure.buildPlayer(VideoPlaybackProfile.VIEWER, MediaSurface.VIEWER)
        val listener = checkNotNull(MediaStartListener.of(player))
        val transfers = listener.newTransferListener()
        val event = EventTime(0L, Timeline.EMPTY, 0, null, 0L, Timeline.EMPTY, 0, null, 0L, 0L)
        listener.onPlaybackStateChanged(event, Player.STATE_BUFFERING)
        val upstream = infrastructure.playbackDataSourceFactory(request).createDataSource()
        var response: MediaResponse? = null
        val source = SniffingDataSource(upstream, { true }, transfers::delivery) { response = it }
        val counts = TransferCounts()
        source.addTransferListener(counts)
        val buffer = ByteArray(8192)
        try {
            source.open(DataSpec.Builder().setUri(request.location).setKey(videoCacheKey(request.location, request.headers)).build())
            assertTrue(source.read(buffer, 0, buffer.size) > 0)
            assertEquals(0L, counts.network)
            tail.countDown()
            while (source.read(buffer, 0, buffer.size) > 0) Unit
        } finally {
            tail.countDown()
            source.close()
            listener.onPlaybackStateChanged(event, Player.STATE_IDLE)
            player.release()
        }
        val timing = MediaTimings.log.snapshot().last().event
        assertEquals(MediaStartPath.JOINED, timing.path)
        assertEquals(MediaProtocol.HTTP_1_1, timing.protocol)
        assertTrue(timing.firstByteMs != null)
        assertEquals(206, response?.status)
        assertTrue(response?.body != null)
        assertEquals(FIRST_SCREEN_HEAD_BYTES, counts.local)
        assertEquals(multiChunkClip.size - FIRST_SCREEN_HEAD_BYTES, counts.network)
        assertEquals(listOf(false, true), counts.initialized)
        assertEquals(counts.initialized, counts.started)
        assertEquals(counts.started, counts.ended)
    }

    private class TransferCounts : TransferListener {
        val initialized = mutableListOf<Boolean>()
        val started = mutableListOf<Boolean>()
        val ended = mutableListOf<Boolean>()
        var network = 0L
        var local = 0L

        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            initialized += isNetwork
        }

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            started += isNetwork
        }

        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork) network += bytesTransferred else local += bytesTransferred
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            ended += isNetwork
        }
    }

    @Test
    fun `trickled reads pack into bounded chunks without corrupting adopted bytes (ADR 0269)`() {
        val trickledBytes = ByteArray(128 * 1024) { ((it * 17) xor (it ushr 5)).toByte() }
        val server = server(mapOf("/trickled.mp4" to FixtureRoute.Trickled(trickledBytes, stepBytes = 512)))
        val clip = VideoPlaybackRequest("${server.base}/trickled.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        infrastructure.prefetchFirstScreen(listOf(clip))
        until { server.requests.size == 1 }

        val bytes = readFullyThroughCache(clip, boundedLocks = true)

        assertEquals(trickledBytes.size, bytes.size)
        assertTrue(bytes.contentEquals(trickledBytes))
    }

    @Test
    fun `a non-range response larger than the head budget or an unknown-total partial response falls back without truncating playback (ADR 0269)`() {
        val server = server(
            mapOf(
                "/noranges.mp4" to FixtureRoute.NoRanges(multiChunkClip),
                "/unknown-total.mp4" to FixtureRoute.UnknownTotalFirstRange(multiChunkClip, sliceBytes = 64 * 1024),
            ),
            acceptDelayMs = 100L,
        )
        val noRanges = VideoPlaybackRequest("${server.base}/noranges.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(noRanges))
        until { server.connections.get() == 1 }
        val fullBytes = readFullyThroughCache(noRanges, boundedLocks = true)
        assertEquals(multiChunkClip.size, fullBytes.size)
        assertTrue(fullBytes.contentEquals(multiChunkClip))

        val unknownTotal = VideoPlaybackRequest("${server.base}/unknown-total.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(unknownTotal))
        until { server.requests.any { it.path == "/unknown-total.mp4" } }
        val recoveredBytes = readFullyThroughCache(unknownTotal, boundedLocks = true)
        assertEquals(multiChunkClip.size, recoveredBytes.size)
        assertTrue(recoveredBytes.contentEquals(multiChunkClip))
    }

    @Test
    fun `a failed early head lets playback fall back cleanly to its own request (ADR 0269)`() {
        val server = server(mapOf("/flaky.mov" to FixtureRoute.FailFirst(movie)))
        val clip = VideoPlaybackRequest("${server.base}/flaky.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        infrastructure.prefetchFirstScreen(listOf(clip))
        until { server.requests.size == 1 }

        val pool = infrastructure.feedPreviewPlayerPool
        val lease = pool.acquire(clip.location, clip.headers, paced = false, mime = clip.mime)
        lease.player.playWhenReady = true
        until { lease.player.playbackState == Player.STATE_READY }
        pool.recycle(lease, retainBinding = true)
        pool.stopForViewer()

        assertTrue(server.requests.size >= 2)
    }

    @Test
    fun `early first-screen prefetch skips metered networks, cached clips, and bounds requests to the first screen (ADR 0269)`() {
        val smallClip = ByteArray(128 * 1024) { it.toByte() }
        val routes = (1..8).associate { "/clip_$it.mp4" to FixtureRoute.Body(multiChunkClip) } +
            mapOf(
                "/small.mp4" to FixtureRoute.Body(smallClip),
                "/manifest.m3u8" to FixtureRoute.Body("#EXTM3U\n".toByteArray(), contentType = "application/x-mpegURL"),
            )
        val server = server(routes)
        val clips = (1..8).map { VideoPlaybackRequest("${server.base}/clip_$it.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4") }

        setMetered(true)
        infrastructure.prefetchFirstScreen(clips)
        Thread.sleep(150L)
        assertEquals(0, server.requests.size)

        setMetered(false)
        val small = VideoPlaybackRequest("${server.base}/small.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        infrastructure.prefetchFirstScreen(listOf(small))
        until { cached(small) == smallClip.size.toLong() }
        val requestsAfterSmall = server.requests.size
        infrastructure.prefetchFirstScreen(listOf(small))
        Thread.sleep(150L)
        assertEquals(requestsAfterSmall, server.requests.size)

        val mixed = listOf(VideoPlaybackRequest("${server.base}/manifest.m3u8", STREAM_FIXTURE_HEADERS, mime = "application/x-mpegURL")) + clips
        infrastructure.prefetchFirstScreen(mixed)
        until { server.requests.count { it.path != "/small.mp4" } >= FIRST_SCREEN_PREFETCH_CARDS }
        Thread.sleep(150L)

        assertEquals(FIRST_SCREEN_PREFETCH_CARDS, server.requests.map { it.path }.filter { it != "/small.mp4" }.distinct().size)
        assertTrue("/manifest.m3u8" in server.paths())
        assertEquals(0L, cached(mixed.first()))
    }

    @Test
    fun `opening the Viewer cancels unadopted heads, manifest warmups, and trailing movie fetches (ADR 0269)`() {
        val headGate = CountDownLatch(1)
        val manifestGate = CountDownLatch(1)
        val server = server(
            mapOf(
                "/stalled.mp4" to FixtureRoute.Gated(multiChunkClip, headGate),
                "/live.m3u8" to FixtureRoute.Gated("#EXTM3U\n".toByteArray(), manifestGate),
                "/tail-stall.mov" to FixtureRoute.HeadRangesOnly(movie, tail = FixtureRoute.TailAnswer.STALL),
            ),
        )
        val stalled = VideoPlaybackRequest("${server.base}/stalled.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val manifest = VideoPlaybackRequest("${server.base}/live.m3u8", STREAM_FIXTURE_HEADERS, mime = "application/x-mpegURL")
        val tailStall = VideoPlaybackRequest("${server.base}/tail-stall.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        infrastructure.prefetchFirstScreen(listOf(stalled, manifest, tailStall), maxBytes = 256 * 1024L)
        until { server.requests.any { it.path == "/stalled.mp4" } && server.requests.any { it.path == "/live.m3u8" } }
        until { server.requests.count { it.path == "/tail-stall.mov" } >= 2 }

        infrastructure.onViewerStreamAcquired()
        headGate.countDown()
        manifestGate.countDown()
        until { infrastructure.activeEarlySpeculativeCount() == 0 }

        assertEquals(0L, cached(stalled))

        val requestsAfterCancel = server.requests.size
        infrastructure.prefetchFirstScreen(listOf(stalled))
        Thread.sleep(150L)
        assertEquals(requestsAfterCancel, server.requests.size)
        infrastructure.onViewerStreamReleased(activeCount = 0)
    }

    @Test
    fun `cache handover during head commit does not wait for a stalled trailing movie fetch (ADR 0269)`() {
        val server = server(
            mapOf("/tail-slow.mov" to FixtureRoute.HeadRangesOnly(movie, tail = FixtureRoute.TailAnswer.STALL)),
        )
        val clip = VideoPlaybackRequest("${server.base}/tail-slow.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        infrastructure.prefetchFirstScreen(listOf(clip), maxBytes = 256 * 1024L)
        until { server.requests.size >= 2 }

        val elapsedMs = System.nanoTime().let { started ->
            val bytes = readThroughCache(clip, boundedLocks = true, length = 256 * 1024L)
            assertEquals(256 * 1024, bytes.size)
            assertTrue(bytes.contentEquals(movie.copyOf(256 * 1024)))
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        }

        assertTrue("Expected cache read without waiting for stalled tail, took ${elapsedMs}ms", elapsedMs < HAND_OVER_WAIT_MS)
    }

    private fun readFullyThroughCache(request: VideoPlaybackRequest, boundedLocks: Boolean): ByteArray =
        readThroughCache(request, boundedLocks, length = C.LENGTH_UNSET.toLong())

    private fun readThroughCache(request: VideoPlaybackRequest, boundedLocks: Boolean, length: Long): ByteArray {
        val source = infrastructure.playbackDataSourceFactory(request, boundedLocks).createDataSource()
        val spec = DataSpec.Builder()
            .setUri(request.location)
            .setKey(videoCacheKey(request.location, request.headers))
            .setLength(length)
            .build()
        val out = ByteArrayOutputStream()
        try {
            source.open(spec)
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = source.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
        } finally {
            source.close()
        }
        return out.toByteArray()
    }

    private fun server(routes: Map<String, FixtureRoute>, acceptDelayMs: Long = 0L): StreamFixtureServer =
        StreamFixtureServer(routes, keepAlive = true, acceptDelayMs = acceptDelayMs).also(servers::add)

    private fun setMetered(metered: Boolean) {
        val type = if (metered) ConnectivityManager.TYPE_MOBILE else ConnectivityManager.TYPE_WIFI
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    private fun cached(request: VideoPlaybackRequest): Long = runBlocking { infrastructure.cachedBytes(request.location, request.headers) }

    private fun until(timeoutMs: Long = 8_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() >= deadline) throw AssertionError("Condition was not met within ${timeoutMs}ms")
            Thread.sleep(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
