package com.theoriacodex.app.ui.components

import androidx.compose.foundation.lazy.staggeredgrid.items
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import android.graphics.drawable.ColorDrawable
import coil.EventListener
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.Fetcher
import coil.request.ImageRequest
import com.theoriacodex.app.media.MediaNetworkOwner
import com.theoriacodex.app.search.FEED_PLAYER_ACTIVATION_DELAY_MS
import com.theoriacodex.app.search.FeedAnimationLookaheadEffect
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.FEED_VIDEO_LOOKAHEAD_SETTLE_MS
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.domain.model.ImageRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = FeedImagePreloadTest.WifiApplication::class)
class FeedImagePreloadTest {
    @get:Rule val compose = createComposeRule()

    class WifiApplication : Application(), MediaNetworkOwner, VideoPlaybackInfrastructureOwner {
        override val mediaNetworkMeteredChanges = MutableStateFlow(false)
        override val mediaNetworkMetered get() = mediaNetworkMeteredChanges.value
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    private val app = ApplicationProvider.getApplicationContext<WifiApplication>()

    private val preloaded = mutableListOf<String>()
    private val given = mutableListOf<String>()
    private val arrival = Channel<Unit>()

    @Before fun installLoader() {
        Coil.setImageLoader(
            ImageLoader.Builder(app)
                .dispatcher(Dispatchers.Unconfined)
                .components { add(Fetcher.Factory<Any> { _, _, _ -> Fetcher { arrival.receive(); DrawableResult(ColorDrawable(), false, DataSource.NETWORK) } }) }
                .eventListener(object : EventListener {
                    override fun onStart(request: ImageRequest) {
                        if (request.parameters.value<Boolean>("theoria.feedPreload") == true) preloaded += request.data.toString()
                    }

                    override fun onCancel(request: ImageRequest) {
                        given += request.data.toString()
                    }
                })
                .build(),
        )
    }

    @After fun resetCoil() = Coil.reset()

    @Test fun `a plain post grid preloads the still card images just past what it shows, then the nearest animation (ADR 0352)`() {
        val animation = ImageRef("a.gif", null, "image/gif")
        val posts = List(40) { testPost(sourcePostId = "p$it").run { if (it % 4 == 3) copy(preview = animation, full = animation, media = listOf(animation)) else this } }
        compose.setContent {
            AdaptivePostGrid(posts, rememberLazyStaggeredGridState(), Modifier.width(360.dp).height(400.dp)) {
                items(posts.size) { Box(Modifier.height(100.dp)) }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(9, preloaded.size)
            assertEquals(preloaded.distinct(), preloaded)
        }
        compose.mainClock.advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 2)
        compose.runOnIdle { assertEquals("a.gif", preloaded.last()) }
    }

    @Test fun `the animations of the cards ahead load one at a time, only while what the feed shows has loaded, and never on a metered network or from a host that is limiting us (ADR 0352)`() {
        val cards = listOf("one", "still", "limited", "two").map { name ->
            val file = if (name == "still") ImageRef("$name.jpg", null, "image/jpeg") else ImageRef("$name.gif", null, "image/gif")
            testPost(sourcePostId = name).copy(preview = if (name == "two") file else ImageRef("$name-poster.jpg", null, "image/jpeg"), full = file, media = listOf(file))
        }
        val loaded = MutableStateFlow(false)
        val ahead = MutableStateFlow(cards)
        compose.setContent { FeedAnimationLookaheadEffect(ahead, loaded, isRateLimited = { it == "limited.gif" }) }
        fun asked(): List<String> {
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 2)
            return compose.runOnIdle { preloaded.toList() }
        }
        assertEquals(emptyList<String>(), asked())

        loaded.value = true
        assertEquals(listOf("one.gif"), asked())

        loaded.value = false
        assertEquals(listOf("one.gif"), asked())
        assertEquals(listOf("one.gif"), given)

        app.mediaNetworkMeteredChanges.value = true
        loaded.value = true
        assertEquals(listOf("one.gif"), asked())

        app.mediaNetworkMeteredChanges.value = false
        assertEquals(listOf("one.gif", "one.gif"), asked())
        arrival.trySend(Unit)
        assertEquals(listOf("one.gif", "one.gif", "two.gif"), asked())

        loaded.value = false
        asked()
        loaded.value = true
        assertEquals(listOf("one.gif", "one.gif", "two.gif", "two.gif"), asked())

        ahead.value = cards.take(1)
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(FEED_PLAYER_ACTIVATION_DELAY_MS)
        assertEquals("a card that scrolled on has joined before its preload ends", listOf("one.gif", "two.gif"), compose.runOnIdle { given.toList() })
        asked()
        assertEquals(listOf("one.gif", "two.gif", "two.gif"), given)
    }
}
