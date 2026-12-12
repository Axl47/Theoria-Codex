@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.MediaTransport
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
class VideoConnectionReuseTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val largeClip = ByteArray(2 * 1024 * 1024) { ((it * 29) xor (it ushr 7)).toByte() }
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
        infrastructure.onViewerStreamReleased(activeCount = 0)
        servers.forEach(StreamFixtureServer::close)
    }

    @Test
    fun `completed range and byte-zero 200 responses keep their HTTP 1_1 connection alive while abandoned mid-body reads still cancel (ADR 0270)`() {
        val small = ByteArray(128 * 1024) { ((it * 19) xor (it ushr 3)).toByte() }
        val server = server(
            mapOf(
                "/a.mp4" to FixtureRoute.Body(largeClip),
                "/b.mp4" to FixtureRoute.Body(largeClip),
                "/small200.mp4" to FixtureRoute.NoRanges(small),
                "/noranges.mp4" to FixtureRoute.NoRanges(largeClip),
            ),
        )
        val client = videoHttpClient(OkHttpClient())
        val factory = AbandoningHttpDataSourceFactory(client)

        readRange(factory, "${server.base}/a.mp4", 0L, 256 * 1024L)
        readRange(factory, "${server.base}/b.mp4", 0L, 256 * 1024L)
        readRange(factory, "${server.base}/small200.mp4", 0L, C.LENGTH_UNSET.toLong())
        readRange(factory, "${server.base}/b.mp4", 0L, 64 * 1024L)
        assertEquals(1, server.connections.get())

        val partial = factory.createDataSource()
        try {
            partial.open(spec("${server.base}/a.mp4", 0L, 512 * 1024L))
            partial.read(ByteArray(1024), 0, 1024)
        } finally {
            partial.close()
        }
        readRange(factory, "${server.base}/b.mp4", 0L, 64 * 1024L)
        assertEquals(2, server.connections.get())

        readRange(factory, "${server.base}/noranges.mp4", 0L, 64 * 1024L)
        readRange(factory, "${server.base}/b.mp4", 0L, 64 * 1024L)
        assertEquals(3, server.connections.get())
    }

    @Test
    fun `prefetch head and trailing movie fetch reuse the same pooled connection (ADR 0270)`() {
        val server = server(
            mapOf(
                "/movie.mov" to FixtureRoute.Body(movie),
                "/next.mov" to FixtureRoute.Body(movie),
            ),
        )
        val first = VideoPlaybackRequest("${server.base}/movie.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val second = VideoPlaybackRequest("${server.base}/next.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        runBlocking {
            infrastructure.prefetch(first, maxBytes = 128 * 1024L)
            infrastructure.prefetch(second, maxBytes = 128 * 1024L)
        }

        assertEquals(1, server.connections.get())
    }

    @Test
    fun `a paused feed chunk finishes draining while idle, returns its connection to the pool, preserves metadata, and delivers exact remaining bytes on resume (ADR 0270)`() {
        val clipA = ByteArray(FEED_MAX_CACHE_CHUNK_BYTES.toInt()) { ((it * 13) xor (it ushr 6)).toByte() }
        val clipC = ByteArray(128 * 1024) { ((it * 7) xor (it ushr 4)).toByte() }
        val server = server(
            mapOf(
                "/a.mp4" to FixtureRoute.Trickled(clipA, stepBytes = 1024),
                "/c.mp4" to FixtureRoute.Body(clipC),
                "/b.mov" to FixtureRoute.Body(movie),
            ),
        )
        val reqA = VideoPlaybackRequest("${server.base}/a.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val reqC = VideoPlaybackRequest("${server.base}/c.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val reqB = VideoPlaybackRequest("${server.base}/b.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        val transferEnds = AtomicInteger()
        val client = videoHttpClient(OkHttpClient())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val drainer = IdleChunkDrainer(scope, allowDrain = { true }, idleDelayMs = 25L)
        val rawFactory = IdleCompletingHttpDataSourceFactory(client, drainer)
        val rawSource = rawFactory.createDataSource()
        rawSource.addTransferListener(countingEndListener(transferEnds))
        val rawCollected = ByteArrayOutputStream()
        try {
            rawSource.open(spec(reqA.location, 0L, FEED_MAX_CACHE_CHUNK_BYTES))
            val buf = ByteArray(16 * 1024)
            readExact(rawSource, buf, 64 * 1024, rawCollected)
            until { transferEnds.get() == 1 }
            assertEquals(reqA.location, rawSource.uri?.toString())
            assertTrue(rawSource.responseHeaders.isNotEmpty())
            assertEquals(206, (rawSource as MediaTransport).responseStatus)

            val second = rawFactory.createDataSource()
            try {
                second.open(spec(reqC.location, 0L, clipC.size.toLong()))
                while (second.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) continue
            } finally {
                second.close()
            }
            assertEquals(1, server.connections.get())

            while (true) {
                val n = rawSource.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                rawCollected.write(buf, 0, n)
            }
            assertEquals(1, transferEnds.get())
        } finally {
            rawSource.close()
            scope.cancel()
        }
        assertTrue(rawCollected.toByteArray().contentEquals(clipA))

        val sourceA = infrastructure.playbackDataSourceFactory(reqA, boundedLocks = true).createDataSource()
        val collected = ByteArrayOutputStream()
        try {
            sourceA.open(
                DataSpec.Builder()
                    .setUri(reqA.location)
                    .setKey(videoCacheKey(reqA.location, reqA.headers))
                    .setPosition(0L)
                    .setLength(512 * 1024L)
                    .build(),
            )
            val buf = ByteArray(16 * 1024)
            readExact(sourceA, buf, 128 * 1024, collected)
            Thread.sleep(IDLE_CHUNK_DRAIN_DELAY_MS + 150L)

            val pool = infrastructure.feedPreviewPlayerPool
            val lease = pool.acquire(reqB.location, reqB.headers, paced = false, mime = reqB.mime)
            lease.player.playWhenReady = true
            until { lease.player.playbackState == Player.STATE_READY }
            pool.recycle(lease, retainBinding = true)
            pool.stopForViewer()
            until { MediaTimings.log.snapshot().lastOrNull()?.event?.surface == MediaSurface.FEED }
            assertEquals(MediaStartPath.WARM_CONNECTION, MediaTimings.log.snapshot().last().event.path)

            while (true) {
                val n = sourceA.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                collected.write(buf, 0, n)
            }
        } finally {
            sourceA.close()
        }
        assertEquals(512 * 1024, collected.size())
        assertTrue(collected.toByteArray().contentEquals(clipA.copyOf(512 * 1024)))
    }

    @Test
    fun `metered networks skip idle chunk drain and Viewer acquisition cancels an active drain with an IO error instead of early EOF (ADR 0270)`() {
        val prefixSize = 32 * 1024
        val meteredSent = CountDownLatch(1)
        val meteredGate = CountDownLatch(1)
        val viewerSent = CountDownLatch(1)
        val viewerGate = CountDownLatch(1)
        val closeSent = CountDownLatch(1)
        val closeGate = CountDownLatch(1)
        val clip = ByteArray(256 * 1024) { ((it * 11) xor (it ushr 5)).toByte() }
        val server = server(
            mapOf(
                "/metered.mp4" to FixtureRoute.GatedTail(clip, prefixSize, meteredSent, meteredGate),
                "/viewer.mp4" to FixtureRoute.GatedTail(clip, prefixSize, viewerSent, viewerGate),
                "/close-draining.mp4" to FixtureRoute.GatedTail(clip, prefixSize, closeSent, closeGate),
            ),
        )
        try {
            setMetered(true)
            val meteredReq = VideoPlaybackRequest("${server.base}/metered.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
            val meteredSource = infrastructure.playbackDataSourceFactory(meteredReq, boundedLocks = true).createDataSource()
            try {
                meteredSource.open(
                    DataSpec.Builder()
                        .setUri(meteredReq.location)
                        .setKey(videoCacheKey(meteredReq.location, meteredReq.headers))
                        .setLength(256 * 1024L)
                        .build(),
                )
                assertTrue(meteredSent.await(3, TimeUnit.SECONDS))
                readExact(meteredSource, ByteArray(8 * 1024), prefixSize, ByteArrayOutputStream())
                Thread.sleep(IDLE_CHUNK_DRAIN_DELAY_MS + 100L)
                assertEquals(0, infrastructure.activeIdleDrainCount())
            } finally {
                meteredGate.countDown()
                meteredSource.close()
            }

            setMetered(false)
            val viewerReq = VideoPlaybackRequest("${server.base}/viewer.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
            val viewerSource = infrastructure.playbackDataSourceFactory(viewerReq, boundedLocks = true).createDataSource()
            val prefixOut = ByteArrayOutputStream()
            try {
                viewerSource.open(
                    DataSpec.Builder()
                        .setUri(viewerReq.location)
                        .setKey(videoCacheKey(viewerReq.location, viewerReq.headers))
                        .setLength(256 * 1024L)
                        .build(),
                )
                assertTrue(viewerSent.await(3, TimeUnit.SECONDS))
                readExact(viewerSource, ByteArray(8 * 1024), prefixSize, prefixOut)
                until { infrastructure.activeIdleDrainCount() == 1 }
                infrastructure.onViewerStreamAcquired()
                until { infrastructure.activeIdleDrainCount() == 0 }
                var sawError = false
                try {
                    val buf = ByteArray(16 * 1024)
                    while (viewerSource.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) continue
                } catch (_: IOException) {
                    sawError = true
                }
                assertTrue("Cancelling an active drain must fail the reader rather than signaling early EOF", sawError)
                assertTrue(prefixOut.toByteArray().contentEquals(clip.copyOf(prefixSize)))
            } finally {
                viewerGate.countDown()
                viewerSource.close()
                infrastructure.onViewerStreamReleased(activeCount = 0)
            }

            val transferEnds = AtomicInteger()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val drainer = IdleChunkDrainer(scope, allowDrain = { true }, idleDelayMs = 20L)
            val closeFactory = IdleCompletingHttpDataSourceFactory(videoHttpClient(OkHttpClient()), drainer)
            val closeSource = closeFactory.createDataSource()
            closeSource.addTransferListener(countingEndListener(transferEnds))
            try {
                closeSource.open(spec("${server.base}/close-draining.mp4", 0L, 256 * 1024L))
                assertTrue(closeSent.await(3, TimeUnit.SECONDS))
                readExact(closeSource, ByteArray(8 * 1024), prefixSize, ByteArrayOutputStream())
                until { drainer.drainingSessionCount() == 1 }
                assertEquals(0, transferEnds.get())
                closeSource.close()
                assertEquals(1, transferEnds.get())
            } finally {
                closeGate.countDown()
                scope.cancel()
            }
        } finally {
            meteredGate.countDown()
            viewerGate.countDown()
            closeGate.countDown()
        }
    }

    @Test
    fun `short 206 responses before document end fail instead of truncating cache length, and compressed or ambiguous framing skips idle drain (ADR 0270)`() {
        val server = server(
            mapOf(
                "/short.mp4" to FixtureRoute.ShortPartial(largeClip, sliceBytes = 128 * 1024),
                "/gzip.mp4" to FixtureRoute.CompressedPartial(largeClip.copyOf(256 * 1024)),
            ),
        )
        val shortReq = VideoPlaybackRequest("${server.base}/short.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val shortSource = infrastructure.playbackDataSourceFactory(shortReq, boundedLocks = true).createDataSource()
        var failed = false
        try {
            shortSource.open(
                DataSpec.Builder()
                    .setUri(shortReq.location)
                    .setKey(videoCacheKey(shortReq.location, shortReq.headers))
                    .build(),
            )
        } catch (_: IOException) {
            failed = true
        } finally {
            shortSource.close()
        }
        assertTrue("Short 206 before document end must throw IOException", failed)
        assertEquals(0L, runBlocking { infrastructure.cachedBytes(shortReq.location, shortReq.headers) })

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val drainer = IdleChunkDrainer(scope, allowDrain = { true }, idleDelayMs = 20L)
        val factory = IdleCompletingHttpDataSourceFactory(videoHttpClient(OkHttpClient()), drainer)
        val gzipSource = factory.createDataSource()
        try {
            gzipSource.open(spec("${server.base}/gzip.mp4", 0L, 256 * 1024L))
            gzipSource.read(ByteArray(4096), 0, 4096)
            Thread.sleep(60L)
            assertEquals(0, drainer.activeSessionCount())
        } finally {
            gzipSource.close()
            scope.cancel()
        }

        assertEquals(
            C.LENGTH_UNSET.toLong(),
            strictResponseBodyLength(mapOf("Transfer-Encoding" to listOf("chunked"), "Content-Length" to listOf("1024"))),
        )
        assertEquals(
            C.LENGTH_UNSET.toLong(),
            strictResponseBodyLength(mapOf("Content-Length" to listOf("1024", "2048"))),
        )
        assertEquals(
            C.LENGTH_UNSET.toLong(),
            strictResponseBodyLength(mapOf("Content-Encoding" to listOf("gzip"), "Content-Length" to listOf("1024"))),
        )
        assertEquals(
            1024L,
            strictResponseBodyLength(mapOf("Content-Encoding" to listOf("identity"), "Content-Length" to listOf("1024", "1024"))),
        )
    }

    @Test
    fun `feed ranges grow to 4 MiB while load checks stay at 512 KiB (ADR 0270, 0272)`() {
        val mib = 1024 * 1024
        val multiChunkClip = largeClip.copyOf(9 * mib)
        val server = server(mapOf("/multi.mp4" to FixtureRoute.Body(multiChunkClip)))
        val clip = VideoPlaybackRequest("${server.base}/multi.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")
        val feedBound = infrastructure.bind(clip, boundedLocks = true).mediaSourceFactory as StreamMediaSourceFactory
        val viewerBound = infrastructure.bind(clip, boundedLocks = false).mediaSourceFactory as StreamMediaSourceFactory
        assertEquals(512 * 1024, feedBound.continueLoadingCheckIntervalBytes)
        assertNull(viewerBound.continueLoadingCheckIntervalBytes)

        val source = infrastructure.playbackDataSourceFactory(clip, boundedLocks = true).createDataSource()
        val out = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri(clip.location).setKey(videoCacheKey(clip.location, clip.headers)).build())
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = source.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
        } finally {
            source.close()
        }

        assertEquals(multiChunkClip.size, out.size())
        assertTrue(out.toByteArray().contentEquals(multiChunkClip))
        assertEquals(1, server.connections.get())
        assertEquals(
            listOf(
                "bytes=0-${mib - 1}",
                "bytes=$mib-${2 * mib - 1}",
                "bytes=${2 * mib}-${4 * mib - 1}",
                "bytes=${4 * mib}-${8 * mib - 1}",
                "bytes=${8 * mib}-",
            ),
            server.ranges,
        )
    }

    @Test
    fun `feed previews load until playback can start or resume even at the byte target and coast once ready (ADR 0270, 0272)`() {
        val control = VideoLoadControlFactory.create(VideoPlaybackProfile.FEED_PREVIEW)
        control.onPrepared(PlayerId.UNSET)
        val timeline = SinglePeriodTimeline(10_000_000L, true, false, false, null, MediaItem.fromUri("https://cdn.example/a.mp4"))
        val periodId = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        fun params(bufferedUs: Long, playWhenReady: Boolean, rebuffering: Boolean = false) = LoadControl.Parameters(
            PlayerId.UNSET, timeline, periodId, 0L, bufferedUs, 1f, playWhenReady, rebuffering, C.TIME_UNSET, C.TIME_UNSET,
        )

        assertTrue(control.shouldContinueLoading(params(bufferedUs = 0L, playWhenReady = false)))
        assertTrue(control.shouldContinueLoading(params(bufferedUs = 500_000L, playWhenReady = false)))
        assertFalse(control.shouldContinueLoading(params(bufferedUs = 900_000L, playWhenReady = false)))
        assertTrue(control.shouldContinueLoading(params(bufferedUs = 900_000L, playWhenReady = true)))

        val allocator = control.getAllocator(PlayerId.UNSET)
        val allocated = mutableListOf<androidx.media3.exoplayer.upstream.Allocation>()
        while (allocator.totalBytesAllocated < FEED_PREVIEW_TARGET_BUFFER_BYTES) {
            allocated += allocator.allocate()
        }
        val starting = params(bufferedUs = 300_000L, playWhenReady = true)
        assertFalse(control.shouldStartPlayback(starting))
        assertTrue(control.shouldContinueLoading(starting))
        val resuming = params(bufferedUs = 900_000L, playWhenReady = true, rebuffering = true)
        assertFalse(control.shouldStartPlayback(resuming))
        assertTrue(control.shouldContinueLoading(resuming))
        assertTrue(control.shouldContinueLoading(params(bufferedUs = 900_000L, playWhenReady = false, rebuffering = true)))
        assertTrue(control.shouldStartPlayback(params(bufferedUs = 1_000_000L, playWhenReady = true, rebuffering = true)))
        assertFalse(control.shouldContinueLoading(params(bufferedUs = 1_500_000L, playWhenReady = true)))
        allocator.release(allocated.removeAt(0))
        assertFalse(control.shouldContinueLoading(params(bufferedUs = 1_500_000L, playWhenReady = true)))
        assertTrue(control.shouldContinueLoading(params(bufferedUs = 900_000L, playWhenReady = true)))
        allocated.forEach(allocator::release)

        val hlsServer = server(streamFixtureRoutes(application.assets))
        val pool = infrastructure.feedPreviewPlayerPool
        val lease = pool.acquire(
            location = "${hlsServer.base}/hls/master.m3u8",
            headers = STREAM_FIXTURE_HEADERS,
            paced = false,
            mime = "application/vnd.apple.mpegurl",
        )
        lease.player.playWhenReady = true
        until { "/hls/video0.ts" in hlsServer.paths() && lease.player.currentTracks.groups.isNotEmpty() }
        assertNull(lease.player.playerError)
        assertNotNull(hlsServer.paths().firstOrNull { it.endsWith(".ts") })
        pool.recycle(lease, retainBinding = false)
    }

    @Test
    fun `a paused non-loading buffering feed player does not block FeedPlaybackLoad idle state (ADR 0270)`() = runBlocking {
        val load = FeedPlaybackLoad()
        val listener = load.listener()
        val eventTime = AnalyticsListener.EventTime(0L, Timeline.EMPTY, 0, null, 0L, Timeline.EMPTY, 0, null, 0L, 0L)

        assertTrue(load.idle.first())

        listener.onPlaybackStateChanged(eventTime, Player.STATE_BUFFERING)
        listener.onIsLoadingChanged(eventTime, false)
        assertTrue(load.idle.first())

        listener.onIsLoadingChanged(eventTime, true)
        assertFalse(load.idle.first())

        listener.onIsLoadingChanged(eventTime, false)
        assertTrue(load.idle.first())

        listener.onPlayWhenReadyChanged(eventTime, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertFalse(load.idle.first())

        listener.onPlayWhenReadyChanged(eventTime, false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertTrue(load.idle.first())
    }

    @Test
    fun `nudging idle chunk drainer accelerates drain only for the targeted owner without affecting other active or newly opened sessions (ADR 0271)`() {
        val server = server(
            mapOf(
                "/old.mp4" to FixtureRoute.Body(largeClip),
                "/playing.mp4" to FixtureRoute.Body(largeClip),
                "/new.mp4" to FixtureRoute.Body(largeClip),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val drainer = IdleChunkDrainer(scope, allowDrain = { true }, idleDelayMs = 800L, nudgedDelayMs = 10L)
        val recycledOwner = Any()
        val playingOwner = Any()
        val recycledFactory = IdleCompletingHttpDataSourceFactory(videoHttpClient(OkHttpClient()), drainer, owner = recycledOwner)
        val playingFactory = IdleCompletingHttpDataSourceFactory(videoHttpClient(OkHttpClient()), drainer, owner = playingOwner)
        val oldSource = recycledFactory.createDataSource()
        val playingSource = playingFactory.createDataSource()
        val newSource = recycledFactory.createDataSource()
        try {
            oldSource.open(spec("${server.base}/old.mp4", 0L, 256 * 1024L))
            oldSource.read(ByteArray(8 * 1024), 0, 8 * 1024)
            playingSource.open(spec("${server.base}/playing.mp4", 0L, 256 * 1024L))
            playingSource.read(ByteArray(8 * 1024), 0, 8 * 1024)
            assertEquals(2, drainer.activeSessionCount())

            val started = System.nanoTime()
            drainer.nudge(recycledOwner)
            until { drainer.activeSessionCount() == 1 }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("Expected nudged session to drain quickly, took ${elapsedMs}ms", elapsedMs < 400L)

            Thread.sleep(60L)
            assertEquals(1, drainer.activeSessionCount())

            newSource.open(spec("${server.base}/new.mp4", 0L, 256 * 1024L))
            newSource.read(ByteArray(8 * 1024), 0, 8 * 1024)
            Thread.sleep(100L)
            assertEquals(2, drainer.activeSessionCount())
        } finally {
            oldSource.close()
            playingSource.close()
            newSource.close()
            scope.cancel()
        }
    }

    private fun readRange(factory: DataSource.Factory, uri: String, position: Long, length: Long) {
        val source = factory.createDataSource()
        try {
            source.open(spec(uri, position, length))
            val buf = ByteArray(16 * 1024)
            while (source.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) continue
        } finally {
            source.close()
        }
    }

    private fun readExact(source: DataSource, buf: ByteArray, totalBytes: Int, out: ByteArrayOutputStream) {
        var readSoFar = 0
        while (readSoFar < totalBytes) {
            val n = source.read(buf, 0, minOf(buf.size, totalBytes - readSoFar))
            assertTrue("Expected positive read, got $n", n > 0)
            out.write(buf, 0, n)
            readSoFar += n
        }
    }

    private fun countingEndListener(ends: AtomicInteger): TransferListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) = Unit
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {
            ends.incrementAndGet()
        }
    }

    private fun spec(uri: String, position: Long, length: Long): DataSpec = DataSpec.Builder()
        .setUri(uri)
        .setPosition(position)
        .setLength(length)
        .setHttpRequestHeaders(STREAM_FIXTURE_HEADERS)
        .build()

    private fun server(routes: Map<String, FixtureRoute>, acceptDelayMs: Long = 0L): StreamFixtureServer =
        StreamFixtureServer(routes, keepAlive = true, acceptDelayMs = acceptDelayMs).also(servers::add)

    private fun setMetered(metered: Boolean) {
        val type = if (metered) ConnectivityManager.TYPE_MOBILE else ConnectivityManager.TYPE_WIFI
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    private fun until(timeoutMs: Long = 8_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.nanoTime() >= deadline) fail("Condition was not met within ${timeoutMs}ms")
            Thread.sleep(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
