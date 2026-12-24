@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.search

import android.app.Application
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.DataSource
import coil.request.ErrorResult
import coil.request.SuccessResult
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.TextResponse
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.RateLimitInterceptor
import com.theoriacodex.sources.http.RateLimitInterceptor.UnrecordedRateLimits
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = FeedCardRecoveryTest.OriginApplication::class)
class FeedCardRecoveryTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    class OriginApplication : Application(), VideoPlaybackInfrastructureOwner, ImageLoaderFactory {
        val videoRequests = AtomicInteger()
        val pictures = CopyOnWriteArrayList<String>()
        val animationRetries = CopyOnWriteArrayList<Boolean>()
        @Volatile var refusals = 0
        @Volatile var refusal = 503
        @Volatile var clock = { 0L }
        @Volatile var picturesArrive: suspend (String) -> Unit = {}
        val outages = HostOutageTracker(clock = { clock() })
        private val movie by lazy { assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() } }

        override val videoPlaybackInfrastructure by lazy {
            VideoPlaybackInfrastructure(this, OkHttpClient.Builder().addInterceptor(RateLimitInterceptor(outages)).addInterceptor(::answer).build())
        }

        private fun answer(chain: Interceptor.Chain): Response {
            val answer = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            if (videoRequests.incrementAndGet() <= refusals) return answer.code(refusal).message("No").body(ByteArray(0).toResponseBody()).build()
            val range = chain.request().header("Range")?.removePrefix("bytes=")?.split('-')
            val first = range?.get(0)?.toInt() ?: 0
            val last = range?.get(1)?.toIntOrNull()?.coerceAtMost(movie.lastIndex) ?: movie.lastIndex
            val body = movie.copyOfRange(first, last + 1)
            return answer.code(if (range == null) 200 else 206).message("OK").header("Content-Length", "${body.size}")
                .apply { if (range != null) header("Content-Range", "bytes $first-$last/${movie.size}") }
                .body(body.toResponseBody()).build()
        }

        override fun newImageLoader() = ImageLoader.Builder(this).components {
            add { chain ->
                val location = chain.request.data.toString()
                val failing = location.endsWith(".gif") && pictures.count { it == location } < refusals
                pictures += location
                if (location.endsWith(".gif")) animationRetries += chain.request.tags.tag<UnrecordedRateLimits>() != null
                picturesArrive(location)
                if (failing) return@add ErrorResult(null, chain.request, IOException("reset"))
                val picture = if (location.endsWith(".gif")) AnimationDrawable() else ColorDrawable()
                SuccessResult(picture, chain.request, DataSource.NETWORK)
            }
        }.build()
    }

    private val origin = ApplicationProvider.getApplicationContext<OriginApplication>()
    private val onScreen = mutableStateOf(true)
    private lateinit var rootView: View

    @Before fun useThisOrigin() = Coil.setImageLoader(origin)

    @Test
    fun `a visible video card the host keeps refusing plays once it answers, untouched (ADR 0301)`() {
        origin.refusals = 10
        showCard(video())

        await { playerOrNull()?.let { it.playbackState == Player.STATE_READY && it.playWhenReady } == true }
        assertTrue("${origin.videoRequests.get()}", origin.videoRequests.get() > 10)
    }

    @Test
    fun `a visible card keeps asking a site that answers 429 without prolonging its hold, and plays within a minute of its answer (ADR 0301)`() {
        origin.clock = { compose.mainClock.currentTime }
        origin.refusals = Int.MAX_VALUE
        origin.refusal = 429
        showCard(video())
        await { origin.outages.isRateLimited(VIDEO) }

        settle(HOLD_AND_MORE_MS, LONG_STEP_MS)
        assertFalse(origin.outages.isRateLimited(VIDEO))
        assertTrue("${origin.videoRequests.get()}", origin.videoRequests.get() > 10)

        origin.refusals = 0
        val answeredAt = compose.mainClock.currentTime
        await { playerOrNull()?.playbackState == Player.STATE_READY }
        assertTrue("${compose.mainClock.currentTime - answeredAt}", compose.mainClock.currentTime - answeredAt < 65_000L)
        assertFalse(origin.outages.isRateLimited(VIDEO))
    }

    @Test
    fun `a card whose first try fails another way starts no hold when its retries meet a 429 (ADR 0301)`() {
        origin.refusals = Int.MAX_VALUE
        showCard(video())
        await { origin.videoRequests.get() > 0 && playerOrNull() == null }
        val asked = origin.videoRequests.get()
        origin.refusal = 429

        await { origin.videoRequests.get() > asked + 3 }

        assertFalse(origin.outages.isRateLimited(VIDEO))
    }

    @Test
    fun `a video the host does not have is not asked for again after the player gives up (ADR 0301)`() {
        origin.refusals = Int.MAX_VALUE
        origin.refusal = 404
        showCard(video())
        await { origin.videoRequests.get() > 0 }
        settle(LONG_WAIT_MS / 2)
        val asked = origin.videoRequests.get()

        settle(LONG_WAIT_MS)

        assertEquals(asked, origin.videoRequests.get())
    }

    @Test
    fun `a refused card that left the screen asks again only when it is back (ADR 0301)`() {
        origin.refusals = Int.MAX_VALUE
        showCard(video())
        await { origin.videoRequests.get() > 0 }
        show(false)
        settle(LONG_WAIT_MS / 2)
        val asked = origin.videoRequests.get()

        settle(LONG_WAIT_MS)
        assertEquals(asked, origin.videoRequests.get())

        origin.refusals = 0
        show(true)
        await { playerOrNull()?.playbackState == Player.STATE_READY }
    }

    @Test
    fun `an animated card whose download fails animates once it loads, with or without a poster (ADR 0301)`() {
        origin.refusals = 3
        for (poster in listOf("https://cdn.test/a.jpg", null)) {
            origin.pictures.clear()
            origin.animationRetries.clear()
            showCard(animation(poster))
            await { origin.pictures.count { it.endsWith(".gif") } > origin.refusals }
            settle(STEP_MS)
            val asked = origin.pictures.size
            settle(LONG_WAIT_MS)
            assertEquals("$poster", asked, origin.pictures.size)
            assertEquals("$poster", listOf(false, true, true, true), origin.animationRetries.take(origin.refusals + 1))
        }
    }

    @Test
    fun `an animated card asks for its animation while its poster still loads, and not again once the poster shows (ADR 0352)`() {
        val poster = CompletableDeferred<Unit>()
        val shown = AtomicInteger()
        origin.picturesArrive = { location ->
            if (location.endsWith(".gif")) awaitCancellation()
            poster.await()
            shown.incrementAndGet()
        }
        showCard(animation("https://cdn.test/slow.jpg"))
        await { origin.animationRetries.size == 1 }

        poster.complete(Unit)
        await { shown.get() > 0 }
        settle(LONG_WAIT_MS / 20)

        assertEquals(1, origin.animationRetries.size)
    }

    @Test
    fun `a Pixiv animation whose frame list fails is asked for again while its card shows (ADR 0301)`() {
        val asked = AtomicInteger()
        val downloads = AtomicInteger()
        val client = PixivUgoiraClient(
            credentialsProvider = Credentials,
            httpClient = NoHttp,
            archiveDirectory = folder.newFolder(),
            metadataFetcher = { _, _ ->
                if (asked.incrementAndGet() <= FRAME_LIST_FAILURES) throw IOException("reset")
                TextResponse(200, FRAME_LIST)
            },
            downloadClient = OkHttpClient.Builder().addInterceptor { downloads.incrementAndGet(); throw IOException("reset") }.build(),
        )
        val frames = ImageRef(null, null, PIXIV_UGOIRA_MIME)
        showCard(testPost(SourceKey.PIXIV, "77").copy(full = frames, media = listOf(frames)), client)

        await { downloads.get() > 0 }
        assertTrue("${asked.get()}", asked.get() > FRAME_LIST_FAILURES)
    }

    private val post = mutableStateOf<Post?>(null)

    private fun showCard(shown: Post, ugoira: PixivUgoiraClient? = null) {
        if (post.value != null) {
            compose.runOnUiThread { post.value = shown }
            return settle(STEP_MS)
        }
        post.value = shown
        compose.mainClock.autoAdvance = false
        compose.setContent {
            rootView = LocalView.current
            Box(Modifier.size(200.dp).clipToBounds()) {
                Box(Modifier.offset(y = if (onScreen.value) 0.dp else 2_000.dp).size(200.dp)) {
                    SearchResultCard(post = checkNotNull(post.value), pixivUgoiraClient = ugoira, onClick = {})
                }
            }
        }
        settle(STEP_MS)
    }

    private fun show(value: Boolean) {
        compose.runOnUiThread { onScreen.value = value }
        settle(STEP_MS)
    }

    private fun video() = testPost(SourceKey.GELBOORU, "clip").withMedia(ImageRef(VIDEO, null, "video/mp4"), null)

    private fun animation(poster: String?) =
        testPost(SourceKey.GELBOORU, "gif$poster").withMedia(ImageRef("https://cdn.test/$poster/a.gif", null, "image/gif"), poster)

    private fun Post.withMedia(ref: ImageRef, poster: String?) =
        copy(preview = poster?.let { ImageRef(it, null, "image/jpeg") } ?: ref, full = ref, media = listOf(ref), width = 100, height = 100)

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) {
                "Timed out: state=${playerOrNull()?.playbackState} error=${playerOrNull()?.playerError} " +
                    "requests=${origin.videoRequests.get()} pictures=${origin.pictures}"
            }
            settle(STEP_MS)
        }
    }

    private fun settle(ms: Long, stepMs: Long = STEP_MS) {
        var left = ms
        do {
            compose.runOnUiThread { Snapshot.sendApplyNotifications() }
            compose.mainClock.advanceTimeBy(stepMs)
            playerOrNull()?.let { shadowOf(it.playbackLooper).idleFor(Duration.ofMillis(stepMs)) }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(stepMs))
            Thread.sleep(2L)
            left -= stepMs
        } while (left > 0)
    }

    private fun playerOrNull(): ExoPlayer? =
        if (::rootView.isInitialized) playerViews(rootView).firstNotNullOfOrNull { it.player as? ExoPlayer } else null

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }

    private object Credentials : SourceCredentialsProvider {
        override suspend fun getPixivTokens() = PixivAuthTokens("access", "refresh", Long.MAX_VALUE)
        override suspend fun savePixivTokens(tokens: PixivAuthTokens) = Unit
        override suspend fun clearPixivTokens() = Unit
    }

    private object NoHttp : SourceHttpClient {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse = error("unused")
        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse = error("unused")
    }

    private companion object {
        const val FRAME_LIST_FAILURES = 12
        const val FRAME_LIST =
            """{"ugoira_metadata":{"zip_urls":{"medium":"https://example.test/a.zip"},"frames":[{"file":"0.png","delay":50}]}}"""
        const val STEP_MS = 50L
        const val LONG_STEP_MS = 500L
        const val LONG_WAIT_MS = 20_000L
        const val HOLD_AND_MORE_MS = 11 * 60_000L
        const val VIDEO = "https://cdn.test/clip.mp4"
    }
}
