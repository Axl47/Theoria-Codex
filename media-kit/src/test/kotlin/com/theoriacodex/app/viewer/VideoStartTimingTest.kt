@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import com.theoriacodex.app.diagnostics.MediaProtocol
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaTimingEvent
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.noteMediaDemand
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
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
class VideoStartTimingTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val server = StreamFixtureServer(
        streamFixtureRoutes(application.assets) +
            mapOf("/streamed.mov" to FixtureRoute.Body(movie), "/prefetched.mov" to FixtureRoute.Body(movie), "/replayed.mov" to FixtureRoute.Body(movie)),
        keepAlive = true,
    )
    private val sharedClientCalls = AtomicInteger()
    private val sharedClient = OkHttpClient.Builder().eventListener(object : EventListener() {
        override fun callStart(call: Call) {
            sharedClientCalls.incrementAndGet()
        }
    }).build()
    private val infrastructure = VideoPlaybackInfrastructure(application, sharedClient)

    @Before fun unmetered() {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    @After fun stopServer() = server.close()

    @Test fun `a viewer start reports its first byte, the negotiated protocol and how it started, a warm-up is neither a start nor bytes, and a prefetch that adds nothing is not one (ADR 0227)`() {
        val streamed = request("/streamed.mov").copy(cache = false)
        val prefetched = request("/prefetched.mov")
        val replayed = request("/replayed.mov")

        val cold = play(streamed, tappedMsAgo = 5_000L)
        val seen = MediaTimings.log.snapshot()
        runBlocking { infrastructure.warmViewerConnection(streamed).join() }
        assertEquals(seen, MediaTimings.log.snapshot())
        val warm = play(streamed)
        runBlocking { infrastructure.prefetch(prefetched, maxBytes = 64L * 1024L) }
        val fromPrefetch = play(prefetched)
        play(replayed) { runBlocking { infrastructure.cachedBytes(replayed.location, replayed.headers) } == movie.size.toLong() }
        runBlocking { infrastructure.prefetch(replayed, maxBytes = 64L * 1024L) }
        val fromCache = play(replayed)

        assertEquals(
            listOf(MediaStartPath.NETWORK, MediaStartPath.WARM_CONNECTION, MediaStartPath.PREFETCH, MediaStartPath.CACHE),
            listOf(cold, warm, fromPrefetch, fromCache).map { it.path },
        )
        assertEquals(listOf(MediaProtocol.HTTP_1_1, MediaProtocol.HTTP_1_1), listOf(cold, warm).map { it.protocol })
        assertTrue("$cold", checkNotNull(cold.firstByteMs) >= 5_000L && checkNotNull(warm.firstByteMs) < 5_000L)
        listOf(cold, warm, fromPrefetch, fromCache).forEach { event ->
            val firstByte = checkNotNull(event.firstByteMs) { "$event" }
            assertTrue("$event", firstByte >= 0L && firstByte <= checkNotNull(event.loadedMs))
        }
    }

    @Test fun `a cold HLS start counts its playlist as the first byte on a new connection, and the shared client still hears every call (ADR 0227)`() {
        val stream = play(VideoPlaybackRequest("${server.base}/hls/master.m3u8", STREAM_FIXTURE_HEADERS, mime = "application/x-mpegURL"))

        assertEquals(MediaStartPath.NETWORK to MediaProtocol.HTTP_1_1, stream.path to stream.protocol)
        assertTrue("${sharedClientCalls.get()} of ${server.requests.size}", sharedClientCalls.get() >= server.requests.size && server.requests.isNotEmpty())
        assertTrue("$stream", checkNotNull(stream.firstByteMs) <= checkNotNull(stream.loadedMs))
    }

    private fun request(path: String) = VideoPlaybackRequest("${server.base}$path", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

    private fun play(request: VideoPlaybackRequest, tappedMsAgo: Long? = null, settled: () -> Boolean = { true }): MediaTimingEvent {
        val seen = MediaTimings.log.snapshot().toSet()
        val pool = infrastructure.viewerVideoPlayerPool
        val lease = pool.acquire(request)
        tappedMsAgo?.let { lease.player.noteMediaDemand(demandedAtMs = SystemClock.elapsedRealtime() - it) }
        until { lease.player.playbackState == Player.STATE_READY && settled() }
        pool.recycle(lease)
        return MediaTimings.log.snapshot().filterNot { it in seen }.single().event
    }

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out; requests: ${server.requests}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
    }
}
