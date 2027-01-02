@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.search

import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.diagnostics.MediaTimingEvent
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.components.ProvideFeedViewport
import com.theoriacodex.app.viewer.MediaTraceSections
import com.theoriacodex.app.viewer.PreviewPresentationTrace
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTrace
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = FeedCardActivationTest.PlayerApplication::class)
class SearchCardResolutionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val resolveCalls = mutableListOf<PostId>()

    @Test
    fun `a visible iwara card asks for its details once`() {
        showCards(listOf(listPost(SourceKey.IWARA)), scroll = ScrollState(0))

        compose.runOnIdle { assertEquals(listOf(PostId(SourceKey.IWARA, "p1")), resolveCalls) }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, resolveCalls.size) }
    }

    @Test
    fun `a visible card asks again when its detail request failed in passing`() {
        val failures = ArrayDeque(listOf(SourceFailureReason.NETWORK, SourceFailureReason.TIMED_OUT))
        showResolvingCard { failures.removeFirstOrNull()?.let { throw SourceAdapterException(it) } }
        compose.waitForIdle()
        assertEquals(1, resolveCalls.size)

        compose.mainClock.advanceTimeBy(FIRST_RETRY_AND_MORE_MS)
        compose.waitForIdle()
        assertEquals(2, resolveCalls.size)

        compose.mainClock.advanceTimeBy(2 * FIRST_RETRY_AND_MORE_MS)
        compose.waitForIdle()
        assertEquals(3, resolveCalls.size)

        compose.mainClock.advanceTimeBy(60_000L)
        compose.waitForIdle()
        assertEquals(3, resolveCalls.size)
    }

    @Test
    fun `a rate limited detail request waits for the card to be shown again, and a refused one stays refused`() {
        var hidden by mutableStateOf(false)
        var reason = SourceFailureReason.RATE_LIMITED
        showResolvingCard({ hidden }) { throw SourceAdapterException(reason) }
        compose.mainClock.advanceTimeBy(120_000L)
        compose.waitForIdle()
        assertEquals(1, resolveCalls.size)

        reason = SourceFailureReason.PARSE
        compose.runOnIdle { hidden = true }
        compose.waitForIdle()
        compose.runOnIdle { hidden = false }
        compose.waitForIdle()
        assertEquals(2, resolveCalls.size)

        compose.mainClock.advanceTimeBy(120_000L)
        compose.waitForIdle()
        assertEquals(2, resolveCalls.size)
    }

    @Test
    fun `an iwara card scrolled out of view spends no request`() {
        val scroll = ScrollState(0)
        showCards(listOf(listPost(SourceKey.IWARA)), scroll, viewportHeight = 40.dp, spacerAbove = 200.dp)

        compose.runOnIdle { assertEquals(emptyList<PostId>(), resolveCalls) }
        compose.runOnIdle { runBlocking { scroll.scrollTo(scroll.maxValue) } }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, resolveCalls.size) }
    }

    @Test
    fun `an on-screen card asks for its details once its post turns out to be a video`() {
        val post = mutableStateOf(listPost(SourceKey.GELBOORU))
        showCard(post)
        compose.runOnIdle { assertEquals(emptyList<PostId>(), resolveCalls) }

        post.value = post.value.copy(isVideo = true)

        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf(PostId(SourceKey.GELBOORU, "p1")), resolveCalls) }
    }

    @Test
    fun `a saved video that names its type but no address asks for its details, as the Viewer does`() {
        showCard(mutableStateOf(listPost(SourceKey.RULE34VIDEO).copy(full = ImageRef(null, null, "video/mp4"), isVideo = true)))

        compose.runOnIdle { assertEquals(listOf(PostId(SourceKey.RULE34VIDEO, "p1")), resolveCalls) }
    }

    @Test
    fun `a detail answer replaces a recovered post, even one that still names a video`() = runBlocking {
        val id = PostId(SourceKey.HITOMI, "p1")
        val broken = listPost(SourceKey.HITOMI).copy(media = listOf(ImageRef("https://cdn.test/old.mp4", null, "video/mp4")))
        val recovered = broken.copy(title = "recovered")
        val working = broken.copy(media = listOf(ImageRef("https://cdn.test/new.mp4", null, "video/mp4")))
        val answer = CompletableDeferred<Post?>()
        var resolvedCalls = 0
        val resolution = SearchCardResolution(id) { resolvedCalls++ }
        val scope = CoroutineScope(Dispatchers.Unconfined)

        resolution.requestPreview(scope) { answer.await() }
        resolution.recover(broken, ImageRef("https://cdn.test/a.jpg", null, "image/jpeg")) { _, _ -> recovered }
        answer.complete(working)

        assertEquals(working, resolution.resolvedPost)
        assertEquals(1, resolvedCalls)
        assertEquals(false, resolution.pending)
        scope.cancel()
    }

    @Test
    fun `a recovery repairs the detail answer, not the listing the card held when its image failed`() = runBlocking {
        val id = PostId(SourceKey.HITOMI, "p1")
        val listed = listPost(SourceKey.HITOMI)
        val working = listed.copy(media = listOf(ImageRef("https://cdn.test/new.mp4", null, "video/mp4")))
        val resolution = SearchCardResolution(id) {}
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val repaired = mutableListOf<Post>()

        resolution.requestPreview(scope) { working }
        val recovered = resolution.recover(listed, ImageRef("https://cdn.test/a.jpg", null, "image/jpeg")) { post, _ ->
            repaired += post
            post.copy(title = "recovered")
        }

        assertEquals(listOf(working), repaired)
        assertEquals(true, recovered)
        assertEquals(working.copy(title = "recovered"), resolution.resolvedPost)
        scope.cancel()
    }

    @Test
    fun `a recovery still running when the detail answer lands is dropped and reports nothing recovered`() = runBlocking {
        val id = PostId(SourceKey.HITOMI, "p1")
        val listed = listPost(SourceKey.HITOMI)
        val working = listed.copy(media = listOf(ImageRef("https://cdn.test/new.mp4", null, "video/mp4")))
        val recovery = CompletableDeferred<Post?>()
        val resolution = SearchCardResolution(id) {}
        val scope = CoroutineScope(Dispatchers.Unconfined)
        var handled: Boolean? = null

        scope.launch {
            handled = resolution.recover(listed, ImageRef("https://cdn.test/a.jpg", null, "image/jpeg")) { _, _ -> recovery.await() }
        }
        resolution.requestPreview(scope) { working }
        recovery.complete(listed.copy(title = "recovered"))

        assertEquals(working, resolution.resolvedPost)
        assertEquals(false, handled)
        scope.cancel()
    }

    @Test
    fun `cards that already carry a video and still gallery posts do not resolve`() {
        val hitomiVideo = listPost(SourceKey.HITOMI).copy(
            media = listOf(ImageRef("https://streaming.example.com/videos/a.mp4", null, "video/mp4")),
        )
        showCards(listOf(hitomiVideo, listPost(SourceKey.GELBOORU)), ScrollState(0), viewportHeight = 2000.dp)
        compose.runOnIdle { assertEquals(emptyList<PostId>(), resolveCalls) }
    }

    @Test
    fun `a video refreshed after a playback error is timed from the card's first demand (ADR 0262)`() {
        val event = timeARefreshedVideo(hideDuringLookup = false)

        assertTrue("$event", checkNotNull(event.resolveMs) >= FIRST_WAIT_MS + LOOKUP_MS)
        assertTrue("$event", checkNotNull(event.loadedMs) >= FIRST_WAIT_MS + LOOKUP_MS)
    }

    @Test
    fun `a card that left view during the refresh times the refreshed video from its return (ADR 0262)`() {
        val event = timeARefreshedVideo(hideDuringLookup = true)

        assertTrue("$event", checkNotNull(event.resolveMs) in LOOKUP_MS until FIRST_WAIT_MS)
    }

    @Test
    fun `only a card that showed a frame restarts its wait, and it opens no wait while showing (ADR 0262)`() {
        var now = 0L
        val activation = FeedVideoActivation { now }
        activation.begin()
        now = 100L
        activation.restartIfShown()
        assertEquals(0L, activation.activatedAtMs)

        activation.firstFrameShown()
        activation.stopWaiting()
        assertEquals(0L, activation.activatedAtMs)
        activation.restartIfShown()
        assertEquals(100L, activation.activatedAtMs)

        activation.stopWaiting()
        assertEquals(null, activation.activatedAtMs)
        activation.firstFrameShown()
        activation.begin()
        assertEquals(null, activation.activatedAtMs)
    }

    @Test
    fun `a failed surface takes its attach slice with it and the replacement opens its own (ADR 0262)`() {
        ShadowTrace.reset()
        val presentation = PreviewPresentationTrace()
        presentation.begin()
        presentation.onSurfaceAttached()
        presentation.onSurfaceAbandoned()
        presentation.onSurfaceAttached()

        val open = ShadowTrace.getCurrentAsyncSections().map { it.sectionName }
        val closed = ShadowTrace.getPreviousAsyncSections().map { it.sectionName }
        assertEquals(1, closed.count { it == MediaTraceSections.PREVIEW_ATTACH_TO_FIRST_FRAME })
        assertTrue("$open", MediaTraceSections.PREVIEW_ATTACH_TO_FIRST_FRAME in open)
        assertTrue("$open", MediaTraceSections.PREVIEW_DEMAND_TO_FIRST_FRAME in open)
    }

    private fun timeARefreshedVideo(hideDuringLookup: Boolean): MediaTimingEvent {
        var hidden by mutableStateOf(false)
        val pool = ApplicationProvider.getApplicationContext<FeedCardActivationTest.PlayerApplication>()
            .videoPlaybackInfrastructure.feedPreviewPlayerPool
        val broken = ImageRef(folder.newFile("broken.mp4").apply { writeText("not a video") }.absolutePath, null, "video/mp4")
        val clip = folder.newFile("fresh.mov").apply {
            writeBytes(
                ApplicationProvider.getApplicationContext<FeedCardActivationTest.PlayerApplication>()
                    .assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() },
            )
        }
        val post = listPost(SourceKey.RULE34VIDEO).copy(full = broken, media = listOf(broken), isVideo = true)
        val refreshGate = CompletableDeferred<Post?>()
        lateinit var rootView: View
        compose.setContent {
            rootView = LocalView.current
            MaterialTheme {
                ProvideFeedViewport {
                    ProvideFeedMotion(ScrollState(0)) {
                        Box(Modifier.size(width = 200.dp, height = 400.dp).clipToBounds()) {
                            SearchResultCard(
                                post = post,
                                modifier = Modifier.offset(y = if (hidden) 2000.dp else 0.dp),
                                pixivUgoiraClient = null,
                                resolvePostById = { id ->
                                    resolveCalls += id
                                    refreshGate.await()
                                },
                                refreshOnPreviewError = true,
                                onClick = {},
                            )
                        }
                    }
                }
            }
        }
        try {
            ShadowSystemClock.advanceBy(Duration.ofMillis(FIRST_WAIT_MS))
            pumpUntil { resolveCalls.isNotEmpty() && playerViews(rootView).isEmpty() }
            if (hideDuringLookup) {
                hidden = true
                compose.waitForIdle()
                ShadowSystemClock.advanceBy(Duration.ofMillis(FIRST_WAIT_MS))
                hidden = false
                compose.waitForIdle()
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LOOKUP_MS))
            val seen = MediaTimings.log.snapshot().toSet()
            val fresh = ImageRef(clip.absolutePath, null, "video/mp4")
            refreshGate.complete(post.copy(full = fresh, media = listOf(fresh)))
            pumpUntil { playerViews(rootView).firstOrNull()?.player?.playbackState == Player.STATE_READY }
            pool.stopForViewer()
            shadowOf(Looper.getMainLooper()).idle()

            return MediaTimings.log.snapshot().single { it !in seen }.event
        } finally {
            refreshGate.cancel()
            pool.stopForViewer()
        }
    }

    @Test
    fun `a card whose video was answered 429 asks its source nothing (ADR 0050)`() {
        assertEquals(0, sourceAsksAfterVideoAnswered(429))
    }

    @Test
    fun `a card whose video failed another way still asks its source for a fresh one (ADR 0050)`() {
        assertEquals(1, sourceAsksAfterVideoAnswered(404))
    }

    private fun sourceAsksAfterVideoAnswered(status: Int): Int {
        resolveCalls.clear()
        val pool = ApplicationProvider.getApplicationContext<FeedCardActivationTest.PlayerApplication>()
            .videoPlaybackInfrastructure.feedPreviewPlayerPool
        val clip = folder.newFile("answered-$status.mov").apply {
            writeBytes(
                ApplicationProvider.getApplicationContext<FeedCardActivationTest.PlayerApplication>()
                    .assets.open("mp4-fixture/trailing-moov.mov").use { it.readBytes() },
            )
        }
        val video = ImageRef(clip.absolutePath, null, "video/mp4")
        val post = listPost(SourceKey.RULE34VIDEO).copy(full = video, media = listOf(video), isVideo = true)
        lateinit var rootView: View
        compose.setContent {
            rootView = LocalView.current
            MaterialTheme {
                ProvideFeedViewport {
                    ProvideFeedMotion(ScrollState(0)) {
                        Box(Modifier.size(width = 200.dp, height = 400.dp).clipToBounds()) {
                            SearchResultCard(
                                post = post,
                                pixivUgoiraClient = null,
                                resolvePostById = { id -> resolveCalls += id; null },
                                refreshOnPreviewError = false,
                                onClick = {},
                            )
                        }
                    }
                }
            }
        }
        try {
            pumpUntil { playerViews(rootView).firstOrNull()?.player?.playbackState == Player.STATE_READY }
            val player = checkNotNull(playerViews(rootView).first().player as? ExoPlayer)
            val answer = HttpDataSource.InvalidResponseCodeException(status, null, null, emptyMap(), DataSpec(Uri.parse("https://video.test/a.mp4")), ByteArray(0))
            player.createMessage { _, _ -> throw ExoPlaybackException.createForSource(answer, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) }.send()
            pumpUntil { playerViews(rootView).isEmpty() }
            repeat(SETTLE_STEPS) {
                compose.mainClock.advanceTimeBy(64L)
                shadowOf(Looper.getMainLooper()).idle()
                compose.waitForIdle()
            }
            return resolveCalls.size
        } finally {
            pool.stopForViewer()
        }
    }

    private fun pumpUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out" }
            compose.mainClock.advanceTimeBy(64L)
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            Thread.sleep(10)
        }
    }

    @Test
    fun `a failed video card retries when a refresh fixes its MIME at the same address (ADR 0268)`() {
        val pool = ApplicationProvider.getApplicationContext<FeedCardActivationTest.PlayerApplication>()
            .videoPlaybackInfrastructure.feedPreviewPlayerPool
        val liveHlsPlaylistWithoutSegments = folder.newFile("clip").apply {
            writeText("#EXTM3U\n#EXT-X-TARGETDURATION:60\n#EXT-X-MEDIA-SEQUENCE:0\n")
        }
        val initialVideo = ImageRef(liveHlsPlaylistWithoutSegments.absolutePath, null, "video/mp4")
        val initialPost = listPost(SourceKey.RULE34VIDEO).copy(
            full = initialVideo,
            media = listOf(initialVideo),
            isVideo = true,
        )
        val postState = mutableStateOf(initialPost)
        val refreshGate = CompletableDeferred<Post?>()
        lateinit var rootView: View
        compose.setContent {
            rootView = LocalView.current
            MaterialTheme {
                ProvideFeedViewport {
                    ProvideFeedMotion(ScrollState(0)) {
                        Box(Modifier.size(width = 200.dp, height = 400.dp).clipToBounds()) {
                            SearchResultCard(
                                post = postState.value,
                                pixivUgoiraClient = null,
                                resolvePostById = { id ->
                                    resolveCalls += id
                                    refreshGate.await()
                                },
                                refreshOnPreviewError = true,
                                onClick = {},
                            )
                        }
                    }
                }
            }
        }
        try {
            val failDeadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            while ((resolveCalls.isEmpty() || playerViews(rootView).isNotEmpty()) && System.nanoTime() < failDeadline) {
                compose.mainClock.advanceTimeBy(64L)
                shadowOf(Looper.getMainLooper()).idle()
                compose.waitForIdle()
                Thread.sleep(10)
            }
            assertEquals(listOf(initialPost.id), resolveCalls)
            assertTrue(playerViews(rootView).isEmpty())

            val correctedVideo = initialVideo.copy(mime = "application/x-mpegURL")
            refreshGate.complete(initialPost.copy(full = correctedVideo, media = listOf(correctedVideo)))

            val retryDeadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
            var retriedMime: String? = null
            while (retriedMime != "application/x-mpegURL" && System.nanoTime() < retryDeadline) {
                compose.mainClock.advanceTimeBy(64L)
                shadowOf(Looper.getMainLooper()).idle()
                compose.waitForIdle()
                retriedMime = playerViews(rootView).firstOrNull()?.player?.currentMediaItem?.localConfiguration?.mimeType
                Thread.sleep(10)
            }
            assertEquals("application/x-mpegURL", retriedMime)
        } finally {
            refreshGate.cancel()
            pool.stopForViewer()
        }
    }

    private companion object {
        const val FIRST_RETRY_AND_MORE_MS = 1_100L
        const val LOOKUP_MS = 5_000L
        const val FIRST_WAIT_MS = 20_000L
        const val SETTLE_STEPS = 20
    }

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun listPost(source: SourceKey): Post = testPost(
        source = source,
        sourcePostId = "p1",
        full = null,
        media = emptyList(),
        isVideo = source == SourceKey.IWARA,
    )

    private fun showResolvingCard(hidden: () -> Boolean = { false }, answer: () -> Unit) {
        compose.setContent {
            MaterialTheme {
                ProvideFeedViewport {
                    Box(Modifier.size(width = 200.dp, height = 400.dp).clipToBounds()) {
                        SearchResultCard(
                            post = listPost(SourceKey.IWARA),
                            modifier = Modifier.offset(y = if (hidden()) 2000.dp else 0.dp),
                            pixivUgoiraClient = null,
                            resolvePostById = { id ->
                                resolveCalls += id
                                answer()
                                null
                            },
                            onClick = {},
                        )
                    }
                }
            }
        }
    }

    private fun showCard(post: androidx.compose.runtime.State<Post>) {
        compose.setContent {
            MaterialTheme {
                ProvideFeedViewport {
                    Box(Modifier.size(width = 200.dp, height = 400.dp).clipToBounds()) {
                        SearchResultCard(
                            post = post.value,
                            pixivUgoiraClient = null,
                            resolvePostById = { id -> resolveCalls += id; null },
                            onClick = {},
                        )
                    }
                }
            }
        }
    }

    private fun showCards(
        posts: List<Post>,
        scroll: ScrollState,
        viewportHeight: androidx.compose.ui.unit.Dp = 400.dp,
        spacerAbove: androidx.compose.ui.unit.Dp = 0.dp,
    ) {
        compose.setContent {
            MaterialTheme {
                ProvideFeedViewport {
                    Box(Modifier.size(width = 200.dp, height = viewportHeight).clipToBounds()) {
                        Column(Modifier.verticalScroll(scroll)) {
                            Box(Modifier.size(width = 200.dp, height = spacerAbove))
                            posts.forEach { post ->
                                SearchResultCard(
                                    post = post,
                                    pixivUgoiraClient = null,
                                    resolvePostById = { id ->
                                        resolveCalls += id
                                        null
                                    },
                                    onClick = {},
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
