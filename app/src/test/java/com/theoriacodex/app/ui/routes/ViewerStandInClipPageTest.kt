package com.theoriacodex.app.ui.routes

import android.app.Application
import android.os.Looper
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.media.MediaDurationAcquirer
import com.theoriacodex.app.media.MediaDurationCoordinator
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.MediaLookupSources
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.app.viewer.ViewerMediaPrefetcher
import com.theoriacodex.app.viewer.ViewerPostResolver
import com.theoriacodex.app.viewer.ViewerQueue
import com.theoriacodex.app.viewer.ViewerScreenCallbacks
import com.theoriacodex.app.viewer.ViewerScreenConfig
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.ViewerViewModel
import com.theoriacodex.app.viewer.requiresLazyMediaResolution
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flow
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = ViewerStandInClipPageTest.PlayerApplication::class)
class ViewerStandInClipPageTest {
    @get:Rule val compose = createComposeRule()

    class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        val opened = CopyOnWriteArrayList<String>()

        @Volatile var finished = false

        override val videoPlaybackInfrastructure by lazy {
            val neverAnswering = OkHttpClient.Builder().addInterceptor { chain ->
                if (chain.request().header("Range") != "bytes=0-0") opened += chain.request().url.encodedPath
                while (!chain.call().isCanceled() && !finished) Thread.sleep(5)
                throw IOException("Canceled")
            }.build()
            VideoPlaybackInfrastructure(this, neverAnswering)
        }
    }

    private val application get() = ApplicationProvider.getApplicationContext<PlayerApplication>()
    private val source = SourceKey.RULE34VIDEO
    private val lookup = MediaLookupSources(expiringLinks = setOf(source), omittedPages = emptySet())
    private val clip = ImageRef("https://cdn.test/preview.mp4", null, "video/mp4")
    private val full = ImageRef("https://cdn.test/full.mp4", null, "video/mp4")
    private val listing = testPost(source, "kvs").copy(full = null, media = listOf(clip))
    private val resolution = CompletableDeferred<Post>()
    private val durations = MediaDurationCoordinator(MediaDurationAcquirer { error("The test post has no duration to acquire") })

    @After fun release() {
        application.finished = true
        durations.close()
    }

    @Test fun `a full video that resolves inside the hold is the only one the page plays (ADR 0229)`() {
        val owner = openListing()
        advance(200)
        assertEquals(emptyList<String>(), application.opened)

        resolution.complete(listing.copy(full = full, media = listOf(full)))

        awaitOpened("/full.mp4")
        advance(1_000)
        assertEquals(listOf("/full.mp4"), application.opened)
        assertEquals(ViewerResolutionStatus.RESOLVED, owner.state.value.currentPage?.resolution?.status)
    }

    @Test fun `a full video that resolves after the hold replaces the clip once (ADR 0229)`() {
        openListing()
        advance(600)
        awaitOpened("/preview.mp4")

        resolution.complete(listing.copy(full = full, media = listOf(full)))

        awaitOpened("/preview.mp4", "/full.mp4")
        advance(1_000)
        assertEquals(listOf("/preview.mp4", "/full.mp4"), application.opened)
    }

    private fun openListing(): ViewerViewModel {
        val retention = ViewerSessionRetentionViewModel()
        retention.retain(ViewerSession(listOf(listing), ViewerLaunchContext("stand-in", 0, ViewerStreamSource.SEARCH, 0)))
        val resolver = object : ViewerPostResolver {
            override fun resolve(session: ViewerSessionIdentity, postId: PostId) = flow<Post?> { emit(resolution.await()) }
            override fun requiresResolution(post: Post) = requiresLazyMediaResolution(post, lookup)
        }
        var owner: ViewerViewModel? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                ViewerRoute(
                    dependencies = ViewerRouteDependencies(
                        retention, resolver,
                        ViewerMediaPrefetcher { _, _, _, _, _ -> ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED) },
                        durations, viewerQueue = ViewerQueue(), restoreSession = { error("A live handoff must not restore") },
                        onCodexUsageTargetChanged = {},
                    ),
                    config = ViewerScreenConfig(mediaLookup = lookup),
                    liveSourceState = ViewerRouteLiveSourceState(),
                    effectCallbacks = ViewerRouteEffectCallbacks(
                        onSavePost = { _, _ -> }, onDownloadMedia = {}, onToggleLike = {},
                        onOpenCreatorProfile = {}, onApplyTag = { _, _, _ -> },
                        onRecoverMedia = { _, _, _, _ -> null }, onLoadMore = {},
                        onDismiss = {}, onRestorationUnavailable = {},
                    ),
                    screenCallbacks = ViewerScreenCallbacks(onGoToSearch = {}),
                    onOwnerChanged = { if (it != null) owner = it },
                )
            }
        }
        pumpUntil("the page never asked for its full video") {
            compose.mainClock.advanceTimeByFrame()
            owner?.state?.value?.currentPage?.resolution?.status == ViewerResolutionStatus.RESOLVING
        }
        return requireNotNull(owner)
    }

    private fun advance(millis: Long) {
        compose.mainClock.advanceTimeBy(millis)
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun awaitOpened(vararg paths: String) {
        pumpUntil("the player opened ${application.opened}") {
            compose.mainClock.advanceTimeByFrame()
            application.opened.size >= paths.size
        }
        assertEquals(paths.toList(), application.opened)
    }

    private fun pumpUntil(message: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            assertTrue(message, System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }
}
