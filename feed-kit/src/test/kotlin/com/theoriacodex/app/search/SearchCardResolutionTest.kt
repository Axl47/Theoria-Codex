package com.theoriacodex.app.search

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.components.ProvideFeedViewport
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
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
    fun `an iwara card scrolled out of view spends no request`() {
        val scroll = ScrollState(0)
        showCards(listOf(listPost(SourceKey.IWARA)), scroll, viewportHeight = 40.dp, spacerAbove = 200.dp)

        compose.runOnIdle { assertEquals(emptyList<PostId>(), resolveCalls) }
        compose.runOnIdle { runBlocking { scroll.scrollTo(scroll.maxValue) } }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(1, resolveCalls.size) }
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
