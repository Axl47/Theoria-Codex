package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.media.MediaNetworkOwner
import com.theoriacodex.app.media.postPlaybackMediaCandidate
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.components.ProvideFeedViewport
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoVariant
import kotlin.random.Random
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = FeedCardNetworkRenditionTest.NetworkApplication::class)
class FeedCardNetworkRenditionTest {
    @get:Rule val compose = createComposeRule()

    class NetworkApplication : Application(), MediaNetworkOwner, VideoPlaybackInfrastructureOwner {
        val metered = MutableStateFlow(true)
        override val mediaNetworkMetered get() = metered.value
        override val mediaNetworkMeteredChanges: Flow<Boolean> get() = metered
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    private val network = ApplicationProvider.getApplicationContext<NetworkApplication>().metered
    private val activation = FeedVideoActivation()
    private var request: VideoPlaybackRequest? = null
    private val location get() = request?.location
    private val video = ImageRef(
        url = BEST,
        localPath = null,
        mime = "video/mp4",
        videoVariants = listOf(VideoVariant(BEST, height = 1080), VideoVariant(SMALL, height = 360)),
    )

    @Test
    fun `a card follows the network until it holds a player (ADR 0302)`() {
        show()
        assertEquals(SMALL, location)

        set(metered = false)
        assertEquals(BEST, location)

        val leased = request
        set(metered = false) { activation.holdPlayback(leased) }
        set(metered = true)
        assertEquals("a network change must not take a held player away", BEST, location)

        set(metered = true) { activation.holdPlayback(null) }
        assertEquals(SMALL, location)
    }

    @Test
    fun `any order of network changes and leases never moves a held player's rendition (ADR 0302)`() {
        show()
        val random = Random(SEED)
        var leased: String? = null
        repeat(RANDOM_MOVES) { move ->
            val metered = if (random.nextBoolean()) !network.value else network.value
            val toggle = random.nextBoolean()
            val composed = checkNotNull(request)
            set(metered) {
                if (toggle) activation.holdPlayback(composed.takeIf { leased == null })
            }
            if (toggle) leased = composed.location.takeIf { leased == null }
            assertEquals("seed $SEED move $move metered=$metered leased=$leased", leased ?: if (metered) SMALL else BEST, location)
        }
    }

    @Test
    fun `a preview keeps the rendition it leased exactly while it holds a player (ADR 0302)`() {
        var active by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            SearchVideoPreview(
                media = video,
                postId = PostId(SourceKey.GELBOORU, "held"),
                mediaIndex = 0,
                sourceKey = SourceKey.GELBOORU,
                playbackDiagnosticsEnabled = false,
                isActive = active,
                keepLeaseWhileInactive = true,
                cardActivation = activation,
                modifier = Modifier.size(80.dp),
            )
        }
        var frames = 0
        while (activation.leasedPlayback == null && frames++ < MAX_FRAMES) compose.mainClock.advanceTimeByFrame()
        assertEquals(SMALL, activation.leasedPlayback?.location)
        set(metered = false)
        compose.mainClock.advanceTimeBy(FEED_PLAYER_ACTIVATION_DELAY_MS * 2)
        assertEquals("a network change right after the lease", SMALL, activation.leasedPlayback?.location)

        compose.runOnUiThread {
            active = false
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(FEED_PLAYER_RELEASE_GRACE_MS / 2)
        assertEquals("the release grace still holds the player", SMALL, activation.leasedPlayback?.location)
        compose.mainClock.advanceTimeBy(FEED_PLAYER_RELEASE_GRACE_MS)
        assertNull(activation.leasedPlayback)
    }

    @Test
    fun `visible prefetch skips a card that still plays its Data saver rendition after Wi-Fi returns (ADR 0322)`() {
        val posts = List(3) { index ->
            testPost(
                source = SourceKey.GELBOORU,
                sourcePostId = "$index",
                full = ImageRef(
                    url = "https://cdn.example/best_$index.mp4",
                    localPath = null,
                    mime = "video/mp4",
                    videoVariants = listOf(
                        VideoVariant("https://cdn.example/best_$index.mp4", height = 1080),
                        VideoVariant("https://cdn.example/small_$index.mp4", height = 360),
                    ),
                ),
            )
        }
        val activations = posts.map { FeedVideoActivation() }
        val cards = arrayOfNulls<VideoPlaybackRequest>(posts.size)
        val grid = LazyStaggeredGridState()
        var visible: List<String>? = null
        compose.setContent {
            ProvideFeedViewport {
                ProvideFeedMotion(grid) {
                    val onPlaced = rememberFeedVisibleVideoRequests(posts, grid) { requests ->
                        visible = requests?.map { it.location.substringAfterLast('/') }
                    }
                    LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(1), Modifier.size(200.dp, 600.dp).onPlaced { onPlaced() }, grid) {
                        items(posts.size) { index ->
                            val post = posts[index]
                            cards[index] = rememberCardVideoPlayback(postPlaybackMediaCandidate(post)?.ref, post.id.source, activations[index])
                            Box(Modifier.size(200.dp, 100.dp))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        val dataSaver = checkNotNull(cards[1])
        assertEquals("small_1.mp4", dataSaver.location.substringAfterLast('/'))

        set(metered = true) { activations[1].holdPlayback(dataSaver) }
        set(metered = false)
        assertEquals(listOf("best_0.mp4", "best_2.mp4"), visible)

        set(metered = false) { activations[1].holdPlayback(null) }
        assertEquals(listOf("best_0.mp4", "best_1.mp4", "best_2.mp4"), visible)
    }

    private fun show() {
        compose.setContent { request = rememberCardVideoPlayback(video, SourceKey.GELBOORU, activation) }
        compose.waitForIdle()
    }

    private fun set(metered: Boolean, lease: () -> Unit = {}) {
        compose.runOnUiThread {
            network.value = metered
            lease()
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
    }

    private companion object {
        const val BEST = "file:///missing/best.mp4"
        const val SMALL = "file:///missing/small.mp4"
        const val SEED = 898
        const val RANDOM_MOVES = 60
        const val MAX_FRAMES = 60
    }
}
