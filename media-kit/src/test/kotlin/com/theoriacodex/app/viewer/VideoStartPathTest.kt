@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.net.Uri
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class VideoStartPathTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val server = StreamFixtureServer(
        mapOf("/trailing.mov" to FixtureRoute.Body(movie), "/head-ranges.mov" to FixtureRoute.HeadRangesOnly(movie),
            "/stale-ranges.mov" to FixtureRoute.HeadRangesOnly(movie, FixtureRoute.TailAnswer.HEAD_BYTES),
            "/wrong-total.mov" to FixtureRoute.HeadRangesOnly(movie, FixtureRoute.TailAnswer.WRONG_TOTAL),
            "/stalled-tail.mov" to FixtureRoute.HeadRangesOnly(movie, FixtureRoute.TailAnswer.STALL),
            "/stalled-head.mov" to FixtureRoute.Stall,
        ),
        keepAlive = true,
    )
    private val shared = OkHttpClient()
    private val infrastructure = VideoPlaybackInfrastructure(application, shared)
    private val clip = VideoPlaybackRequest("${server.base}/trailing.mov", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

    @Before fun unmetered() = activeNetwork(ConnectivityManager.TYPE_WIFI)

    @After fun stopServer() = server.close()

    @Test fun `playback reuses the connection its warm-up opened, which a client offering other protocols cannot warm (ADR 0229)`() {
        shared.newCall(Request.Builder().url(clip.location).headers(clip.headers.toHeaders()).header("Range", "bytes=0-0").build())
            .execute().use { it.body.bytes() }
        readStart()
        assertEquals(2, server.connections.get())

        runBlocking { infrastructure.warmViewerConnection(clip) }
        val warmed = server.connections.get()
        readStart()
        runBlocking { infrastructure.warmViewerConnection(clip) }

        assertEquals(3, warmed)
        assertEquals(3, server.connections.get())
        assertEquals(listOf("bytes=0-0", null, "bytes=0-0", null), server.ranges.toList())
    }

    @Test fun `a metered network never warms a connection (ADR 0229)`() {
        activeNetwork(ConnectivityManager.TYPE_MOBILE)

        runBlocking { infrastructure.warmViewerConnection(clip) }

        assertEquals(0, server.connections.get())
    }

    @Test fun `prefetch also caches the movie box a file keeps after its media, so opening it never asks for the tail (ADR 0229)`() {
        val head = 64L * 1024L
        val moovStart = movie.size - MOOV_BYTES

        runBlocking { infrastructure.prefetch(clip, maxBytes = head) }
        assertEquals(head + MOOV_BYTES, runBlocking { infrastructure.cachedBytes(clip.location, clip.headers) })
        val prefetched = server.ranges.size

        val pool = infrastructure.viewerVideoPlayerPool
        val lease = pool.acquire(clip)
        until { lease.player.playbackState == Player.STATE_READY }
        pool.recycle(lease)

        val opened = server.ranges.drop(prefetched)
        assertTrue("$opened", opened.none { range -> range?.removePrefix("bytes=")?.substringBefore('-')?.toLong() == moovStart.toLong() })
    }

    @Test fun `a tail the server answers with the whole file is refused once, before its body is read (ADR 0229)`() {
        val head = 64L * 1024L
        val tail = "bytes=${movie.size - MOOV_BYTES}-${movie.size - 1}"
        val wholeFile = clip.copy(location = "${server.base}/head-ranges.mov")

        runBlocking { infrastructure.prefetch(wholeFile, maxBytes = head) }

        assertEquals(head, runBlocking { infrastructure.cachedBytes(wholeFile.location, wholeFile.headers) })
        assertEquals(listOf("bytes=0-${head - 1}", tail), server.ranges.toList())
    }

    @Test fun `a tail answered with the wrong byte span or file length is never cached (ADR 0229)`() {
        val head = 64L * 1024L
        for (path in listOf("/stale-ranges.mov", "/wrong-total.mov")) {
            val lying = clip.copy(location = "${server.base}$path")

            runBlocking { infrastructure.prefetch(lying, maxBytes = head) }

            assertEquals(path, head, runBlocking { infrastructure.cachedBytes(lying.location, lying.headers) })
        }
    }

    @Test fun `cancelling a prefetch abandons its tail read at once, even while the server stalls (ADR 0229)`() {
        val stalled = clip.copy(location = "${server.base}/stalled-tail.mov")
        val prefetch = CoroutineScope(Dispatchers.IO).launch { infrastructure.prefetch(stalled, maxBytes = 64L * 1024L) }
        until { server.ranges.size == 2 }

        val started = System.nanoTime()
        runBlocking { prefetch.cancelAndJoin() }

        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(1))
    }

    @Test fun `cancelling a prefetch abandons its head read at once, even while the server stalls (ADR 0229)`() {
        val stalled = clip.copy(location = "${server.base}/stalled-head.mov")
        val prefetch = CoroutineScope(Dispatchers.IO).launch { infrastructure.prefetch(stalled, maxBytes = 64L * 1024L) }
        until { server.ranges.size == 1 }

        val started = System.nanoTime()
        runBlocking { prefetch.cancelAndJoin() }

        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(1))
    }

    @Test fun `a seek leaves a request the host has not answered at once, in the feed and the Viewer (ADR 0273)`() {
        val stalled = clip.copy(location = "${server.base}/stalled-head.mov")
        for (inFeed in listOf(true, false)) {
            val asked = server.ranges.size
            val source = infrastructure.playbackDataSourceFactory(stalled, boundedLocks = inFeed).createDataSource()
            val open = FutureTask { runCatching { source.open(DataSpec(Uri.parse(stalled.location))) }.also { source.close() } }
            val loader = thread(isDaemon = true) { open.run() }
            until { server.ranges.size > asked }

            loader.interrupt()

            assertTrue("$inFeed", open.get(1, TimeUnit.SECONDS).exceptionOrNull() is IOException)
        }
    }

    @Test fun `a partly cached stream is still warmed, since playback needs the network past its cached head (ADR 0229)`() {
        runBlocking { infrastructure.prefetch(clip, maxBytes = 64L * 1024L) }

        runBlocking { infrastructure.warmViewerConnection(clip) }

        assertEquals("bytes=0-0", server.ranges.last())
    }

    @Test fun `a tail range is judged on the answer after the site key retry, not the refusal before it (ADR 0229)`() {
        val keyRetry = shared.newBuilder().addInterceptor { chain ->
            val refused = chain.proceed(chain.request())
            if (refused.code != 403) return@addInterceptor refused
            refused.close()
            chain.proceed(chain.request().newBuilder().apply { STREAM_FIXTURE_HEADERS.forEach { (name, value) -> header(name, value) } }.build())
        }.build()

        val source = ProgressiveVideoHttp(keyRetry, speculative = true)
        try {
            source.open(DataSpec.Builder().setUri(clip.location).setPosition(movie.size - 1L).setLength(1).build())
            assertEquals(206, source.responseStatus)
        } finally {
            source.close()
        }
    }

    @Test fun `two warm-ups of one origin in the same millisecond open one connection (ADR 0229)`() {
        val slow = StreamFixtureServer(mapOf("/clip.mov" to FixtureRoute.Body(movie)), keepAlive = true, acceptDelayMs = 200L)
        val warmer = VideoConnectionWarmer(videoHttpClient(shared)) { 0L }
        val location = "${slow.base}/clip.mov"

        val warmed = runBlocking(Dispatchers.IO) {
            listOf(async { warmer.warm(location, STREAM_FIXTURE_HEADERS) }, async { warmer.warm(location, STREAM_FIXTURE_HEADERS) }).awaitAll()
        }
        slow.close()

        assertEquals(listOf(false, true), warmed.sorted())
        assertEquals(1, slow.connections.get())
    }

    @Test fun `the box walk finds a movie box only after the media data, reading sizes in both widths and refusing impossible ones (ADR 0229)`() {
        fun box(type: String, size: Long, large: Boolean = false) =
            if (large) bytes(1, type) + java.nio.ByteBuffer.allocate(Long.SIZE_BYTES).putLong(size).array() else bytes(size.toInt(), type)
        val boxes = mapOf(0L to box("ftyp", 24), 24L to box("mdat", 1_000, large = true))
        assertEquals(1_024L, mp4TrailingMovieStart(2_000) { boxes[it] })
        assertNull(mp4TrailingMovieStart(2_000) { mapOf(0L to box("ftyp", 24), 24L to box("moov", 900))[it] })
        assertNull(mp4TrailingMovieStart(1_024) { boxes[it] })
        assertNull(mp4TrailingMovieStart(2_000) { mapOf(0L to box("ftyp", 24), 24L to box("mdat", Long.MAX_VALUE, large = true))[it] })
        assertNull(mp4TrailingMovieStart(2_000) { mapOf(0L to box("ftyp", 24), 24L to box("mdat", 8, large = true))[it] })
    }

    private fun bytes(size: Int, type: String) = java.nio.ByteBuffer.allocate(8).putInt(size).put(type.toByteArray()).array()

    private fun readStart() {
        val source = infrastructure.dataSourceFactory(clip.headers).createDataSource()
        source.open(DataSpec(Uri.parse(clip.location)))
        source.read(ByteArray(1_024), 0, 1_024)
        source.close()
    }

    private fun activeNetwork(type: Int) {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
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

private const val MOOV_BYTES = 649
