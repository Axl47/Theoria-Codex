@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.media

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSpec
import coil.ImageLoader
import coil.request.CachePolicy
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.app.media.spool.SpoolGifFetcher
import com.theoriacodex.app.media.spool.SpoolPolicy
import com.theoriacodex.app.media.spool.feedGifRequest
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.readThrough
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CardRetryRateLimitTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun `a picture, GIF or video a card asks for again leaves a 429 out of the site's hold, and any other request records it (ADR 0301)`() {
        val loads = mapOf<String, (ScriptedMediaHost, Boolean) -> Unit>(
            "picture" to { host, isRetry -> image(host, "https://cdn.test/a.jpg", null, isRetry) },
            "GIF" to { host, isRetry -> image(host, "https://cdn.test/a.gif", ProgressiveGif.FEED_CARD, isRetry) },
            "feed video" to { host, isRetry -> video(host, VideoPlaybackRequest("https://cdn.test/a.mp4", emptyMap()), boundedLocks = true, isRetry) },
            "video" to { host, isRetry -> video(host, VideoPlaybackRequest("https://cdn.test/a.mp4", emptyMap()), boundedLocks = false, isRetry) },
            "segmented video" to { host, isRetry ->
                video(host, VideoPlaybackRequest("https://cdn.test/a.m3u8", emptyMap(), mime = MimeTypes.APPLICATION_M3U8), boundedLocks = true, isRetry)
            },
        )
        for ((media, load) in loads) {
            for (isRetry in listOf(true, false)) {
                val host = ScriptedMediaHost(ByteArray(0)).apply { status = 429 }
                load(host, isRetry)
                assertTrue(media, host.requests.isNotEmpty())
                assertEquals("$media retry=$isRetry", !isRetry, host.outages.isRateLimited("https://cdn.test/"))
            }
        }
    }

    @Test
    fun `a GIF download started by a card's retry records a 429 once someone else takes it over, and the other way round (ADR 0301)`() = runBlocking {
        for (retryFirst in listOf(true, false)) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val host = ScriptedMediaHost(ByteArray(FILE_BYTES), acceptsRanges = false).apply { holdWholeAfter = FILE_BYTES / 2L }
            val spool = MediaSpool(temporary.newFolder(), host.client, SpoolPolicy(backoffMs = 1L), scope = scope)
            fun request(isRetry: Boolean) = feedGifRequest(ScriptedMediaHost.URL, Headers.EMPTY, isRetry)
            val first = spool.open(request(retryFirst), AdmissionRole.VISIBLE_CARD) { lease ->
                withTimeout(LOAD_TIMEOUT_MS) { lease.entry.state.first { it.head != null } }
                lease.entry
            }
            host.status = 429
            val second = spool.open(request(!retryFirst), AdmissionRole.VISIBLE_CARD) { lease ->
                withTimeout(LOAD_TIMEOUT_MS) { runCatching { lease.awaitComplete() } }
                lease.entry
            }
            assertSame(first, second)
            assertTrue("${host.requests.size}", host.requests.size > 1)
            assertEquals("retry first: $retryFirst", retryFirst, host.outages.isRateLimited(ScriptedMediaHost.URL))
            scope.cancel()
        }
    }

    private fun image(host: ScriptedMediaHost, url: String, gif: ProgressiveGif?, isRetry: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val spool = MediaSpool(temporary.newFolder(), host.client, scope = scope)
        val loader = ImageLoader.Builder(context).okHttpClient(host.client).diskCachePolicy(CachePolicy.DISABLED)
            .components { add(SpoolGifFetcher.Factory({ spool }, newStart = { null })) }.build()
        val request = MediaRequestFactory.imageRequest(
            context, url, SourceKey.GELBOORU, crossfade = false, targetWidthPx = 10, targetHeightPx = 10, progressiveGif = gif, isCardRetry = isRetry,
        )
        val result = scope.async { loader.execute(request) }
        val deadline = System.nanoTime() + LOAD_TIMEOUT_MS * 1_000_000
        while (!result.isCompleted) {
            check(System.nanoTime() < deadline) { "$url never finished" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5L)
        }
        scope.cancel()
    }

    private fun video(host: ScriptedMediaHost, request: VideoPlaybackRequest, boundedLocks: Boolean, isRetry: Boolean) {
        val infrastructure = VideoPlaybackInfrastructure(context, host.client)
        val source = infrastructure.playbackDataSourceFactory(request, boundedLocks, isCardRetry = isRetry).createDataSource()
        assertThrows(IOException::class.java) { readThrough(source, DataSpec(Uri.parse(request.location))) }
        infrastructure.cache.release()
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 20_000L
        const val FILE_BYTES = 200_000
    }
}
