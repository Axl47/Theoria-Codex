@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimitInterceptor
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun `a warm-up answered with an error does not count as warmed (ADR 0050)`() = runBlocking {
        assertFalse(VideoConnectionWarmer(OkHttpClient()).warm(server.base + "/missing.mp4", STREAM_FIXTURE_HEADERS))
        assertTrue(VideoConnectionWarmer(OkHttpClient()).warm(server.base + "/clip.mp4", STREAM_FIXTURE_HEADERS))
    }
}
