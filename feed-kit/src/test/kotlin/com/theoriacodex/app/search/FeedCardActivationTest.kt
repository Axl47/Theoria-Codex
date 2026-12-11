package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.app.viewer.ViewerReturnTransition
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = FeedCardActivationTest.PlayerApplication::class)
class FeedCardActivationTest {
    @get:Rule val compose = createComposeRule()

    class PlayerApplication : Application(), VideoPlaybackInfrastructureOwner {
        override val videoPlaybackInfrastructure by lazy { VideoPlaybackInfrastructure(this) }
    }

    private val pool
        get() = ApplicationProvider.getApplicationContext<PlayerApplication>().videoPlaybackInfrastructure.feedPreviewPlayerPool
    private val scroll = ScrollState(0)
    private val pager = ScrollState(0)
    private lateinit var scope: CoroutineScope

    @Test
    fun `every card of a standing feed leases its player at once (ADR 0262)`() {
        val cards = showCards(count = 6)
        show(cards, true)
        advance(SETTLE_MS)
        assertEquals(6, pool.activePlayerCount())
    }

    @Test
    fun `cards that pass through a fling never lease a player (ADR 0262)`() {
        val cards = showCards(count = 20)
        val fling = startScrolling()
        var mostLeased = 0
        cards.forEach { card ->
            show(listOf(card), true)
            advance(FEED_PLAYER_ACTIVATION_DELAY_MS - 2 * FRAME_MS)
            mostLeased = maxOf(mostLeased, pool.activePlayerCount())
            show(listOf(card), false)
        }
        assertEquals(0, mostLeased)

        show(cards.take(1), true)
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS + SETTLE_MS)
        assertEquals(1, pool.activePlayerCount())
        fling.cancel()
    }

    @Test
    fun `a card waiting out a fling starts as soon as the fling ends (ADR 0262)`() {
        val cards = showCards(count = 2)
        val fling = startScrolling()
        show(cards, true)
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS / 3)
        assertEquals(0, pool.activePlayerCount())
        fling.cancel()
        advance(SETTLE_MS)
        assertEquals(2, pool.activePlayerCount())
    }

    @Test
    fun `a card outside any tracked scroll container keeps the activation delay (ADR 0262)`() {
        val cards = showCards(count = 1, tracked = false)
        show(cards, true)
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS - 2 * FRAME_MS)
        assertEquals(0, pool.activePlayerCount())
        advance(2 * SETTLE_MS)
        assertEquals(1, pool.activePlayerCount())
    }

    @Test
    fun `cards wait for a returning Viewer to land and keep the players they hold (ADR 0262)`() {
        val transition = ViewerReturnTransition()
        returnViewer(transition)
        val cards = showCards(count = 2, transition = transition)
        show(cards, true)
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS + SETTLE_MS)
        assertEquals(0, pool.activePlayerCount())

        compose.runOnUiThread {
            transition.finishLanding()
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        assertEquals(2, pool.activePlayerCount())

        compose.runOnUiThread {
            returnViewer(transition)
            Snapshot.sendApplyNotifications()
        }
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS + SETTLE_MS)
        assertEquals(2, pool.activePlayerCount())
    }

    @Test
    fun `a Viewer that starts returning while a card waits holds the start until it lands (ADR 0262)`() {
        val transition = ViewerReturnTransition()
        val cards = showCards(count = 1, transition = transition)
        val fling = startScrolling()
        show(cards, true)
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS / 3)
        compose.runOnUiThread {
            returnViewer(transition)
            Snapshot.sendApplyNotifications()
        }
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS + SETTLE_MS)
        fling.cancel()
        advance(SETTLE_MS)
        assertEquals(0, pool.activePlayerCount())

        compose.runOnUiThread {
            transition.finishLanding()
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        assertEquals(1, pool.activePlayerCount())
    }

    @Test
    fun `the gap between a drag and its fling does not start waiting cards (ADR 0262)`() {
        val cards = showCards(count = 2)
        val drag = startScrolling()
        show(cards, true)
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS / 3)
        compose.runOnUiThread { drag.cancel() }
        withinFrame()
        compose.runOnUiThread { Snapshot.sendApplyNotifications() }
        withinFrame()
        check(!scroll.isScrollInProgress)
        lateinit var fling: Job
        compose.runOnUiThread {
            fling = scope.launch(start = CoroutineStart.UNDISPATCHED) { scroll.scroll { awaitCancellation() } }
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        assertEquals(0, pool.activePlayerCount())
        fling.cancel()
        advance(SETTLE_MS)
        assertEquals(2, pool.activePlayerCount())
    }

    @Test
    fun `a card that becomes active between a drag and its fling waits (ADR 0262)`() {
        val cards = showCards(count = 2)
        val drag = startScrolling()
        compose.runOnUiThread { drag.cancel() }
        withinFrame()
        compose.runOnUiThread { Snapshot.sendApplyNotifications() }
        withinFrame()
        check(!scroll.isScrollInProgress)
        show(cards, true)
        compose.mainClock.advanceTimeByFrame()
        lateinit var fling: Job
        compose.runOnUiThread {
            fling = scope.launch(start = CoroutineStart.UNDISPATCHED) { scroll.scroll { awaitCancellation() } }
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        assertEquals(0, pool.activePlayerCount())
        fling.cancel()
        advance(SETTLE_MS)
        assertEquals(2, pool.activePlayerCount())
    }

    @Test
    fun `a card in a still list waits while the pager around it moves (ADR 0262)`() {
        val cards = showCards(count = 1, insidePager = true)
        val swipe = startScrolling(pager)
        show(cards, true)
        advance(FEED_PLAYER_ACTIVATION_DELAY_MS / 3)
        assertEquals(0, pool.activePlayerCount())
        swipe.cancel()
        advance(SETTLE_MS)
        assertEquals(1, pool.activePlayerCount())
    }

    private fun returnViewer(transition: ViewerReturnTransition) {
        val post = PostId(SourceKey.GELBOORU, "card_0")
        transition.openedFrom("grid", post = post)
        transition.begin(post)
    }

    private fun showCards(
        count: Int,
        tracked: Boolean = true,
        transition: ViewerReturnTransition? = null,
        insidePager: Boolean = false,
    ): List<MutableState<Boolean>> {
        val active = List(count) { mutableStateOf(false) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            val cards: @Composable () -> Unit = {
                Column {
                    active.forEachIndexed { index, isActive ->
                        SearchVideoPreview(
                            media = ImageRef(url = null, localPath = "/missing/clip_$index.mp4", mime = "video/mp4"),
                            postId = PostId(SourceKey.GELBOORU, "card_$index"),
                            mediaIndex = 0,
                            sourceKey = SourceKey.GELBOORU,
                            playbackDiagnosticsEnabled = false,
                            isActive = isActive.value,
                            modifier = Modifier.size(80.dp),
                        )
                    }
                }
            }
            CompositionLocalProvider(LocalViewerReturnTransition provides transition) {
                val list: @Composable () -> Unit = { if (tracked) ProvideFeedMotion(scroll, cards) else cards() }
                if (insidePager) ProvideFeedMotion(pager, list) else list()
            }
        }
        advance(SETTLE_MS)
        return active
    }

    private fun startScrolling(state: ScrollState = scroll): Job {
        val job = scope.launch { state.scroll { awaitCancellation() } }
        advance(FRAME_MS)
        check(state.isScrollInProgress)
        return job
    }

    private fun show(cards: List<MutableState<Boolean>>, active: Boolean) = compose.runOnUiThread {
        cards.forEach { it.value = active }
        Snapshot.sendApplyNotifications()
    }

    private fun advance(ms: Long) = compose.mainClock.advanceTimeBy(ms)

    private fun withinFrame() = compose.mainClock.advanceTimeBy(1, ignoreFrameDuration = true)

    private companion object {
        const val FRAME_MS = 16L
        const val SETTLE_MS = 3 * FRAME_MS
    }
}
