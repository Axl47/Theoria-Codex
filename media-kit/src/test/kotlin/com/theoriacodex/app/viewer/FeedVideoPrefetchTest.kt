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
        mapOf("/trailing.mov" to FixtureRoute.Body(movie), "/stalls.mov" to FixtureRoute.StallAfter(movie, SERVED_BEFORE_STALL)),
        keepAlive = true,
    )
    private val infrastructure = VideoPlaybackInfrastructure(application, OkHttpClient())
    private val stalling = VideoPlaybackRequest("${server.base}/stalls.mov", STREAM_FIXTURE_HEADERS)

    @Before fun unmetered() {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    @After fun stopServer() = server.close()

    @Test fun `a card that comes on screen mid-prefetch plays the committed head from the cache, never asks for it again, and records PREFETCH (ADR 0262)`() {
        infrastructure.feedVideoLookahead.update(listOf(stalling))
        until { server.ranges.size == 1 }
        Thread.sleep(STALL_SETTLE_MS)

        infrastructure.feedVideoLookahead.update(emptyList())
        until { cached(stalling) == SERVED_BEFORE_STALL.toLong() }
        val pool = infrastructure.feedPreviewPlayerPool
        val lease = pool.acquire(stalling.location, stalling.headers)
        lease.player.playWhenReady = true
        until { lease.player.playbackState == Player.STATE_READY }
        pool.recycle(lease, retainBinding = true)
        pool.stopForViewer()
        until { MediaTimings.log.snapshot().lastOrNull()?.event?.surface == MediaSurface.FEED }

        assertEquals("bytes=0-${FEED_VIDEO_PREFETCH_BYTES - 1}", server.ranges.first())
        assertTrue("${server.ranges}", server.ranges.drop(1).none { it == null || it.startsWith("bytes=0-") })
        assertEquals(MediaStartPath.PREFETCH, MediaTimings.log.snapshot().last().event.path)
    }

    @Test fun `a feed prefetch never waits for a range another writer is filling, and fetches nothing for it (ADR 0262)`() {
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

    @Test fun `opening the Viewer stops the feed's look-ahead at once (ADR 0262)`() {
        infrastructure.feedVideoLookahead.update(listOf(stalling))
        until { server.ranges.size == 1 }
        Thread.sleep(STALL_SETTLE_MS)

        infrastructure.onViewerStreamAcquired()

        until { cached(stalling) == SERVED_BEFORE_STALL.toLong() }
    }

    @Test fun `a feed prefetch also caches a movie box kept after the media (ADR 0262)`() {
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
private const val STALL_SETTLE_MS = 300L
private const val TRAILING_MOOV_BYTES = 649
