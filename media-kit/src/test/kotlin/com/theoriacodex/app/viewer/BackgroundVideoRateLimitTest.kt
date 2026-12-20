@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimitInterceptor
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BackgroundVideoRateLimitTest {
    private val application = RuntimeEnvironment.getApplication()
    private val movie = application.assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() }
    private val server = StreamFixtureServer(mapOf("/clip.mp4" to FixtureRoute.Body(movie, "video/mp4")), keepAlive = true)

    @After fun stop() = server.close()

    @Test fun `while a video host is held, Viewer prefetch and warm-ups send it nothing (ADR 0050)`() = runBlocking {
        val outages = HostOutageTracker().apply { record(server.base, HostOutageKind.RATE_LIMITED) }
        val rateLimits = RateLimitInterceptor(outages)
        val client = OkHttpClient.Builder().addInterceptor(rateLimits.beforeConnecting).addNetworkInterceptor(rateLimits).build()
        val infrastructure = VideoPlaybackInfrastructure(application, client)
        val request = VideoPlaybackRequest(server.base + "/clip.mp4", STREAM_FIXTURE_HEADERS, mime = "video/mp4")

        infrastructure.warmViewerConnection(request)
        val prefetched = infrastructure.prefetch(request)

        assertEquals(ViewerPrefetchOutcome.FAILED, prefetched.outcome)
        assertEquals(emptyList<String>(), server.paths())
    }

    @Test fun `a warm-up answered 429 does not count as warmed, while any other answer still leaves a warm connection (ADR 0050)`() = runBlocking {
        fun answering(code: Int) = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body("".toResponseBody()).build()
        }.build()

        assertEquals(listOf(false, true, true), listOf(429, 404, 206).map { VideoConnectionWarmer(answering(it)).warm("https://cdn.example/$it.mp4", emptyMap()) })
    }

    @Test fun `only a visible card and a press may still reach a held video host (ADR 0050)`() {
        assertEquals(setOf(VideoDemand.VISIBLE, VideoDemand.PRESS), VideoDemand.entries.filterNot { it.standsDownWhileHeld }.toSet())
    }
}
