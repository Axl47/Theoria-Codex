@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import androidx.media3.common.Player
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class FeedVideoPrefetchTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val server = StreamFixtureServer(
        mapOf(
            "/trailing.mov" to FixtureRoute.Body(movie),
            "/stalls.mov" to FixtureRoute.StallAfter(movie, SERVED_BEFORE_STALL),
            "/fails-once.mov" to FixtureRoute.FailFirst(movie),
            "/tail-stalls-once.mov" to FixtureRoute.StallFirstTail(movie, TAIL_BEFORE_STALL),
            "/ignores-resumed-ranges.mov" to FixtureRoute.HeadRangesOnly(movie),
            "/one-chunk.mp4" to FixtureRoute.Body(ByteArray(VIDEO_CACHE_CHUNK_BYTES.toInt()) { it.toByte() }),
        ),
        keepAlive = true,
    )
    private val infrastructure = VideoPlaybackInfrastructure(application, OkHttpClient())
    private val grid = infrastructure.feedWindow().apply { show() }
    private val stalling = VideoPlaybackRequest("${server.base}/stalls.mov", STREAM_FIXTURE_HEADERS)

    @Before fun unmetered() {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    @After fun stop() {
        grid.hide()
        server.close()
    }

    @Test fun `a card that leaves the window for the screen mid-prefetch plays the written head from the cache and records PREFETCH (ADR 0263)`() {
        grid.adjacent(listOf(stalling))
        until { server.ranges.size == 1 }
        Thread.sleep(STALL_SETTLE_MS)

        val pool = infrastructure.feedPreviewPlayerPool
        val started = System.nanoTime()
        grid.adjacent(emptyList())
        val lease = pool.acquire(stalling.location, stalling.headers)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(1))
        lease.player.playWhenReady = true
        until { lease.player.playbackState == Player.STATE_READY }
        pool.recycle(lease, retainBinding = true)
        pool.stopForViewer()
        until { MediaTimings.log.snapshot().lastOrNull()?.event?.surface == MediaSurface.FEED }

        assertEquals("bytes=0-${FEED_VIDEO_PREFETCH_BYTES - 1}", server.ranges.first())
        assertTrue("${server.ranges}", server.ranges.drop(1).none { it == null || it.startsWith("bytes=0-") })
        assertEquals(MediaStartPath.PREFETCH, MediaTimings.log.snapshot().last().event.path)
    }

    @Test fun `a prefetch whose first request fails stops there and never fetches past its budget (ADR 0263)`() {
        val clip = VideoPlaybackRequest("${server.base}/fails-once.mov", STREAM_FIXTURE_HEADERS)

        runCatching { runBlocking { infrastructure.prefetch(clip, maxBytes = 64L * 1024L, waitForWriters = false) } }

        assertTrue("${server.ranges}", server.ranges.all { it == "bytes=0-65535" })
        assertTrue(cached(clip) <= 64L * 1024L)
    }

    @Test fun `a prefetch resuming its head refuses a server that ignores the range instead of downloading the prefix again (ADR 0263)`() {
        val clip = VideoPlaybackRequest("${server.base}/ignores-resumed-ranges.mov", STREAM_FIXTURE_HEADERS)
        runBlocking { infrastructure.prefetch(clip, maxBytes = 64L * 1024L, waitForWriters = false) }
        assertEquals(64L * 1024L, cached(clip))

        runCatching { runBlocking { infrastructure.prefetch(clip, maxBytes = 128L * 1024L, waitForWriters = false) } }

        assertEquals(64L * 1024L, cached(clip))
    }

    @Test fun `a prefetch longer than a file that ends on a cache chunk caches all of it and succeeds (ADR 0263)`() {
        val clip = VideoPlaybackRequest("${server.base}/one-chunk.mp4", STREAM_FIXTURE_HEADERS)

        val result = runBlocking { infrastructure.prefetch(clip, maxBytes = VIDEO_CACHE_CHUNK_BYTES * 2) }

        assertEquals("${server.ranges}", ViewerPrefetchOutcome.WARMED, result.outcome)
        assertEquals(VIDEO_CACHE_CHUNK_BYTES, cached(clip))
    }

    @Test fun `a movie box left half-written by a cancelled prefetch is completed by the next one (ADR 0263)`() {
        val clip = VideoPlaybackRequest("${server.base}/tail-stalls-once.mov", STREAM_FIXTURE_HEADERS)
        val first = CoroutineScope(Dispatchers.IO).launch { infrastructure.prefetch(clip, maxBytes = 64L * 1024L, waitForWriters = false) }
        until { server.ranges.size == 2 }
        Thread.sleep(STALL_SETTLE_MS)
        runBlocking { first.cancelAndJoin() }
        until { cached(clip) == 64L * 1024L + TAIL_BEFORE_STALL }

        runBlocking { infrastructure.prefetch(clip, maxBytes = 64L * 1024L) }

        assertEquals(64L * 1024L + TRAILING_MOOV_BYTES, cached(clip))
    }

    @Test fun `a card that starts while a prefetch is still fetching the movie box records PREFETCH (ADR 0263)`() {
        val clip = VideoPlaybackRequest("${server.base}/tail-stalls-once.mov", STREAM_FIXTURE_HEADERS)
        val prefetch = CoroutineScope(Dispatchers.IO).launch { infrastructure.prefetch(clip, maxBytes = 64L * 1024L) }
        until { server.ranges.size == 2 }

        val pool = infrastructure.feedPreviewPlayerPool
        val lease = pool.acquire(clip.location, clip.headers)
        lease.player.playWhenReady = true
        until { lease.player.playbackState == Player.STATE_READY }
        pool.recycle(lease, retainBinding = true)
        pool.stopForViewer()
        until { MediaTimings.log.snapshot().lastOrNull()?.event?.surface == MediaSurface.FEED }

        assertEquals(MediaStartPath.PREFETCH, MediaTimings.log.snapshot().last().event.path)
        runBlocking { prefetch.cancelAndJoin() }
    }

    @Test fun `a feed prefetch never waits for a range another writer is filling, and fetches nothing for it (ADR 0263)`() {
        val holder = CoroutineScope(Dispatchers.IO).launch { infrastructure.prefetch(stalling, maxBytes = 256L * 1024L) }
        until { server.ranges.size == 1 }
        Thread.sleep(STALL_SETTLE_MS)

        val started = System.nanoTime()
        val result = runBlocking { infrastructure.prefetch(stalling, maxBytes = 64L * 1024L, waitForWriters = false) }

        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(1))
        assertEquals(ViewerPrefetchOutcome.FAILED, result.outcome)
        assertEquals(1, server.ranges.size)
        runBlocking { holder.cancelAndJoin() }
    }

    @Test fun `a feed prefetch that finds the movie box held by another writer reports the card unfinished, and the next pass completes it (ADR 0263)`() {
        val clip = VideoPlaybackRequest("${server.base}/trailing.mov", STREAM_FIXTURE_HEADERS)
        val held = checkNotNull(infrastructure.cache.startReadWriteNonBlocking(clip.transferKey, movie.size - 1L, 1L))

        val yielded = runBlocking { infrastructure.prefetch(clip, maxBytes = 64L * 1024L, waitForWriters = false) }
        infrastructure.cache.releaseHoleSpan(held)
        val retried = runBlocking { infrastructure.prefetch(clip, maxBytes = 64L * 1024L, waitForWriters = false) }

        assertEquals(ViewerPrefetchOutcome.WARMED, yielded.outcome)
        assertFalse(yielded.complete)
        assertTrue(retried.complete)
        assertEquals(64L * 1024L + TRAILING_MOOV_BYTES, cached(clip))
    }

    @Test fun `opening the Viewer stops the feed's look-ahead at once (ADR 0263)`() {
        grid.adjacent(listOf(stalling))
        until { server.ranges.size == 1 }
        Thread.sleep(STALL_SETTLE_MS)

        val started = System.nanoTime()
        infrastructure.onViewerStreamAcquired()

        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(1))
        until { cached(stalling) == SERVED_BEFORE_STALL.toLong() }
    }

    @Test fun `a feed prefetch also caches a movie box kept after the media (ADR 0263)`() {
        val clip = VideoPlaybackRequest("${server.base}/trailing.mov", STREAM_FIXTURE_HEADERS)

        runBlocking { infrastructure.prefetch(clip, maxBytes = 64L * 1024L, waitForWriters = false) }

        assertEquals(64L * 1024L + TRAILING_MOOV_BYTES, cached(clip))
    }

    private fun cached(request: VideoPlaybackRequest) = runBlocking { infrastructure.cachedBytes(request.location, request.headers) }

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out; ranges: ${server.ranges}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
    }
}

private const val SERVED_BEFORE_STALL = 100 * 1024
private const val TAIL_BEFORE_STALL = 200
private const val STALL_SETTLE_MS = 300L
private const val TRAILING_MOOV_BYTES = 649
