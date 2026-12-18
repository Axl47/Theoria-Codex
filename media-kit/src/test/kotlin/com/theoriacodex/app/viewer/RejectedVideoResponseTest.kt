@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.os.Looper
import com.theoriacodex.app.diagnostics.MediaBodyKind
import com.theoriacodex.app.diagnostics.MediaFailure
import com.theoriacodex.app.diagnostics.MediaResponseType
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaTimingEvent
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.noteMediaSource
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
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
class RejectedVideoResponseTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val page = ("<!DOCTYPE html><html><head><title>Verifying</title></head><body>" + "x".repeat(16_000) + "</body></html>").toByteArray()
    private val server = StreamFixtureServer(
        mapOf(
            "/verify.mp4" to FixtureRoute.Body(page, "text/html; charset=utf-8"),
            "/cached.mp4" to FixtureRoute.Body(page, "text/html"),
            "/gif.mp4" to FixtureRoute.Body("GIF89a".toByteArray() + ByteArray(2_000), "video/mp4"),
            "/cut.mp4" to FixtureRoute.Body(movie.copyOf(TRUNCATED_BYTES), "video/mp4"),
            "/burst.mp4" to FixtureRoute.TooManyRequests(),
            "/limited.mp4" to FixtureRoute.TooManyRequests(retryAfter = "600"),
        ),
        keepAlive = true,
    )
    private val infrastructure = VideoPlaybackInfrastructure(application)
    private val entries = CopyOnWriteArrayList<String>()

    @Before fun capture() {
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
        Diagnostics.install(DiagnosticSink { area, message, _ -> entries += "[$area] $message" })
    }

    @After fun stop() {
        server.close()
        Diagnostics.install { _, _, _ -> }
    }

    @Test fun `an HTML page served as a video says so in the record and the failure log, without its address (ADR 0265)`() {
        val record = play("/verify.mp4")

        assertEquals(MediaFailure.PARSE, record.failure)
        assertEquals(page.size.toLong(), record.bytesLoaded)
        assertEquals(Triple(200, MediaResponseType.HTML, MediaBodyKind.HTML), Triple(record.responseStatus, record.responseType, record.responseBody))
        assertEquals(MediaStartPath.NETWORK, record.path)
        assertTrue(MediaTimings.log.report().lines().last(), "failure=PARSE status=200 contentType=HTML body=HTML" in MediaTimings.log.report().lines().last())
        assertTrue(entries.toString(), entries.any {
            "source=gelbooru" in it && "status=200" in it && "contentType=text/html" in it && "body=HTML" in it && "127.0.0.1" !in it
        })
    }

    @Test fun `a GIF behind a video address and a cut-short movie are told apart from a page (ADR 0265)`() {
        val gif = play("/gif.mp4")
        val cut = play("/cut.mp4")

        assertEquals(Triple(200, MediaResponseType.VIDEO, MediaBodyKind.GIF), Triple(gif.responseStatus, gif.responseType, gif.responseBody))
        assertEquals(MediaFailure.IO, cut.failure)
        assertEquals(Triple(200, MediaResponseType.VIDEO, MediaBodyKind.VIDEO), Triple(cut.responseStatus, cut.responseType, cut.responseBody))
        val lines = MediaTimings.log.report().lines().takeLast(2)
        assertTrue(lines.toString(), "status=200 contentType=VIDEO body=GIF" in lines[0] && "status=200 contentType=VIDEO body=VIDEO" in lines[1])
        assertTrue(entries.toString(), entries.any { "status=200 contentType=video/mp4 body=GIF" in it } && entries.any { "body=VIDEO" in it && "ERROR_CODE_IO" in it })
    }

    @Test fun `the cache serves the same bytes again and the record says it came from the cache (ADR 0265)`() {
        val first = play("/cached.mp4")
        val cachedBytes = kotlinx.coroutines.runBlocking { infrastructure.cachedBytes(server.base + "/cached.mp4", STREAM_FIXTURE_HEADERS) }
        val again = play("/cached.mp4")

        assertEquals(MediaStartPath.NETWORK, first.path)
        assertEquals(page.size.toLong(), cachedBytes)
        assertTrue("$again", again.path == MediaStartPath.CACHE || again.path == MediaStartPath.PREFETCH)
        assertNull(again.responseStatus)
        assertEquals(MediaBodyKind.HTML, again.responseBody)
        assertTrue(MediaTimings.log.report().lines().last(), "path=CACHE" in MediaTimings.log.report().lines().last() && "status=" !in MediaTimings.log.report().lines().last())
    }

    @Test fun `a video answered 429 is asked once more after a short wait, and not again when told to wait longer (ADR 0050)`() {
        play("/burst.mp4")
        play("/limited.mp4")

        assertEquals(listOf(2, 1), listOf("/burst.mp4", "/limited.mp4").map { path -> server.paths().count { it == path } })
    }

    private fun play(path: String): MediaTimingEvent {
        val seen = MediaTimings.log.snapshot().toSet()
        val pool = infrastructure.viewerVideoPlayerPool
        val lease = pool.acquire(VideoPlaybackRequest(server.base + path, STREAM_FIXTURE_HEADERS, mime = "video/mp4"))
        lease.player.noteMediaSource("gelbooru")
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (lease.player.playerError == null) {
            check(System.nanoTime() < deadline) { "No error; requests: ${server.requests}" }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
        pool.recycle(lease)
        return MediaTimings.log.snapshot().filterNot { it in seen }.single().event
    }

    private companion object {
        const val TRUNCATED_BYTES = 4_096
    }
}
