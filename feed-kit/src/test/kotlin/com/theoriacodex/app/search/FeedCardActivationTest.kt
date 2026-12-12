package com.theoriacodex.app.search

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.adaptiveFeedColumns
import com.theoriacodex.app.ui.components.AdaptivePostGrid
import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.components.ProvideFeedViewport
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
    private lateinit var rootView: View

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

    @Test
    fun `a standing card leases and attaches its player to PlayerView in one frame (ADR 0266)`() {
        val active = mutableStateOf(false)
        val activation = FeedVideoActivation { 1_234L }
        var activatedAtAttach: Long? = null
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            rootView = LocalView.current
            ProvideFeedMotion(scroll) {
                SearchVideoPreview(
                    media = ImageRef(url = null, localPath = "/missing/standing_0.mp4", mime = "video/mp4"),
                    postId = PostId(SourceKey.GELBOORU, "standing_0"),
                    mediaIndex = 0,
                    sourceKey = SourceKey.GELBOORU,
                    playbackDiagnosticsEnabled = false,
                    isActive = active.value,
                    keepLeaseWhileInactive = true,
                    cardActivation = activation,
                    modifier = Modifier.size(80.dp),
                )
            }
        }
        advance(SETTLE_MS)
        (rootView as ViewGroup).setOnHierarchyChangeListener(
            object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) {
                    if (activatedAtAttach == null) activatedAtAttach = activation.activatedAtMs
                }

                override fun onChildViewRemoved(parent: View?, child: View?) = Unit
            },
        )
        compose.runOnUiThread {
            active.value = true
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1_234L, activatedAtAttach)
        assertEquals(1, pool.activePlayerCount())
        val view = playerViews(rootView).single()
        assertNotNull(view.player)
        assertEquals(true, view.player?.playWhenReady)
    }

    @Test
    fun `an off-screen card recycles its player at once while a visible card hidden by the Viewer keeps its release grace (ADR 0266)`() {
        val active = listOf(mutableStateOf(false), mutableStateOf(false))
        val keepLease = listOf(mutableStateOf(true), mutableStateOf(true))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            rootView = LocalView.current
            ProvideFeedMotion(scroll) {
                Column {
                    active.indices.forEach { index ->
                        SearchVideoPreview(
                            media = ImageRef(url = null, localPath = "/missing/grace_$index.mp4", mime = "video/mp4"),
                            postId = PostId(SourceKey.GELBOORU, "grace_$index"),
                            mediaIndex = 0,
                            sourceKey = SourceKey.GELBOORU,
                            playbackDiagnosticsEnabled = false,
                            isActive = active[index].value,
                            keepLeaseWhileInactive = keepLease[index].value,
                            modifier = Modifier.size(80.dp),
                        )
                    }
                }
            }
        }
        advance(SETTLE_MS)
        compose.runOnUiThread {
            active.forEach { it.value = true }
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(2, pool.activePlayerCount())

        compose.runOnUiThread {
            active[0].value = false
            keepLease[0].value = false
            active[1].value = false
            keepLease[1].value = true
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(1, pool.activePlayerCount())

        advance(FEED_PLAYER_RELEASE_GRACE_MS - 2 * FRAME_MS)
        assertEquals(1, pool.activePlayerCount())
        advance(4 * FRAME_MS)
        assertEquals(0, pool.activePlayerCount())
    }

    @Test
    fun `scrolling one row off screen and the next row on screen in one pass reuses the recycled players (ADR 0266)`() {
        val active = List(4) { mutableStateOf(false) }
        val keepLease = List(4) { mutableStateOf(false) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            rootView = LocalView.current
            ProvideFeedMotion(scroll) {
                Column {
                    active.indices.forEach { index ->
                        SearchVideoPreview(
                            media = ImageRef(url = null, localPath = "/missing/swap_$index.mp4", mime = "video/mp4"),
                            postId = PostId(SourceKey.GELBOORU, "swap_$index"),
                            mediaIndex = 0,
                            sourceKey = SourceKey.GELBOORU,
                            playbackDiagnosticsEnabled = false,
                            isActive = active[index].value,
                            keepLeaseWhileInactive = keepLease[index].value,
                            modifier = Modifier.size(80.dp),
                        )
                    }
                }
            }
        }
        advance(SETTLE_MS)
        compose.runOnUiThread {
            active[0].value = true
            active[1].value = true
            keepLease[0].value = true
            keepLease[1].value = true
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        val initialPlayers = playerViews(rootView).mapNotNull { it.player }
        assertEquals(2, initialPlayers.size)

        compose.runOnUiThread {
            active[0].value = false
            active[1].value = false
            keepLease[0].value = false
            keepLease[1].value = false
            active[2].value = true
            active[3].value = true
            keepLease[2].value = true
            keepLease[3].value = true
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        assertEquals(2, pool.activePlayerCount())
        val enteringPlayers = playerViews(rootView).mapNotNull { it.player }
        assertEquals(2, enteringPlayers.size)
        enteringPlayers.forEach { entering ->
            assertTrue(initialPlayers.any { it === entering })
        }
    }

    @Test
    fun `unplacing a still-composed card inside ProvideFeedViewport drops visibility and recycles its player even after a viewport update (ADR 0266)`() {
        val placeCard = mutableStateOf(true)
        val viewportHeight = mutableStateOf(500.dp)
        var cardComposed = false
        var cardVisible = false
        val post = testPost(
            sourcePostId = "stale_bounds",
            preview = ImageRef(null, null, "image/jpeg"),
            full = ImageRef(url = null, localPath = "/missing/stale_bounds.mp4", mime = "video/mp4"),
            media = listOf(ImageRef(url = null, localPath = "/missing/stale_bounds.mp4", mime = "video/mp4")),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            rootView = LocalView.current
            ProvideFeedMotion(scroll) {
                Box(Modifier.size(200.dp, viewportHeight.value)) {
                    ProvideFeedViewport {
                        val shouldPlace = placeCard.value
                        Layout(
                            content = {
                                DisposableEffect(Unit) {
                                    cardComposed = true
                                    onDispose { cardComposed = false }
                                }
                                SearchResultCard(
                                    post = post,
                                    pixivUgoiraClient = null,
                                    mediaAspectRatio = 1f,
                                    showTitle = false,
                                    onClick = null,
                                    onViewportChanged = { visible -> cardVisible = visible },
                                )
                            },
                        ) { measurables, constraints ->
                            val placeable = measurables.single().measure(constraints)
                            layout(placeable.width, placeable.height) {
                                if (shouldPlace) placeable.place(0, 0)
                            }
                        }
                    }
                }
            }
        }
        advance(SETTLE_MS)
        assertTrue(cardComposed)
        assertTrue(cardVisible)
        assertEquals(1, pool.activePlayerCount())

        compose.runOnUiThread {
            placeCard.value = false
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        assertTrue(cardComposed)
        assertFalse(cardVisible)
        assertEquals(0, pool.activePlayerCount())

        compose.runOnUiThread {
            viewportHeight.value = 540.dp
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        assertTrue(cardComposed)
        assertFalse(cardVisible)
        assertEquals(0, pool.activePlayerCount())

        compose.runOnUiThread {
            placeCard.value = true
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        assertTrue(cardVisible)
        assertEquals(1, pool.activePlayerCount())
        pool.stopForViewer()
    }

    @Test
    fun `scrolling AdaptivePostGrid down by one row recycles scrolled-off video cards (ADR 0266)`() {
        val gridState = LazyStaggeredGridState()
        val posts = (1..8).map { index ->
            val media = ImageRef(url = null, localPath = "/missing/grid_$index.mp4", mime = "video/mp4")
            testPost(sourcePostId = "grid_$index", preview = ImageRef(null, null, "image/jpeg"), full = media, media = listOf(media))
        }
        val visiblePosts = mutableSetOf<String>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            rootView = LocalView.current
            BoxWithConstraints(Modifier.size(411.dp, 891.dp)) {
                val columns = adaptiveFeedColumns(maxWidth.value)
                val colWidth = (maxWidth - 6.dp * (columns - 1)) / columns
                val ratio = (colWidth / (maxHeight * 0.58f)).coerceIn(0.35f, 1.2f)
                AdaptivePostGrid(posts, gridState, Modifier.fillMaxSize()) {
                    items(posts, key = { it.id.sourcePostId }) { post ->
                        SearchResultCard(
                            post = post,
                            pixivUgoiraClient = null,
                            mediaAspectRatio = ratio,
                            showTitle = false,
                            onClick = null,
                            onViewportChanged = { visible ->
                                if (visible) visiblePosts += post.id.sourcePostId else visiblePosts -= post.id.sourcePostId
                            },
                        )
                    }
                }
            }
        }
        advance(SETTLE_MS)
        assertEquals(4, pool.activePlayerCount())

        compose.runOnUiThread { scope.launch { gridState.scrollToItem(2) } }
        advance(SETTLE_MS * 2)
        val afterViews = playerViews(rootView).mapNotNull { it.player }
        assertEquals(4, pool.activePlayerCount())
        assertEquals(setOf("grid_3", "grid_4", "grid_5", "grid_6"), visiblePosts)
        val enteringPlayers = afterViews.filter {
            val seg = it.currentMediaItem?.localConfiguration?.uri?.lastPathSegment
            seg == "grid_5.mp4" || seg == "grid_6.mp4"
        }
        assertEquals(2, enteringPlayers.size)

        compose.runOnUiThread { scope.launch { gridState.scrollToItem(0) } }
        advance(SETTLE_MS * 2)
        assertEquals(setOf("grid_1", "grid_2", "grid_3", "grid_4"), visiblePosts)
        assertEquals(4, pool.activePlayerCount())
        pool.stopForViewer()
    }

    @Test
    fun `an entering card during an active grid scroll waits until scroll settles while the scrolled-off row recycles and reuses pooled players (ADR 0266)`() {
        val gridState = LazyStaggeredGridState()
        val posts = (1..8).map { index ->
            val media = ImageRef(url = null, localPath = "/missing/drag_$index.mp4", mime = "video/mp4")
            testPost(sourcePostId = "drag_$index", preview = ImageRef(null, null, "image/jpeg"), full = media, media = listOf(media))
        }
        var rowHeightPx = 0f
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            rootView = LocalView.current
            BoxWithConstraints(Modifier.size(411.dp, 891.dp)) {
                val columns = adaptiveFeedColumns(maxWidth.value)
                val colWidth = (maxWidth - 6.dp * (columns - 1)) / columns
                val ratio = (colWidth / (maxHeight * 0.58f)).coerceIn(0.35f, 1.2f)
                rowHeightPx = with(LocalDensity.current) { (colWidth / ratio + 12.dp).toPx() }
                AdaptivePostGrid(posts, gridState, Modifier.fillMaxSize()) {
                    items(posts, key = { it.id.sourcePostId }) { post ->
                        SearchResultCard(
                            post = post,
                            pixivUgoiraClient = null,
                            mediaAspectRatio = ratio,
                            showTitle = false,
                            onClick = null,
                        )
                    }
                }
            }
        }
        advance(SETTLE_MS)
        val initialPlayers = playerViews(rootView).mapNotNull { it.player }
        assertEquals(4, initialPlayers.size)
        assertEquals(4, pool.activePlayerCount())

        lateinit var drag: Job
        compose.runOnUiThread {
            drag = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                gridState.scroll {
                    scrollBy(rowHeightPx)
                    awaitCancellation()
                }
            }
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS)
        check(gridState.isScrollInProgress)
        val visibleIndices = gridState.layoutInfo.visibleItemsInfo.map { it.index }.toSet()
        assertEquals(setOf(2, 3, 4, 5), visibleIndices)
        assertEquals(2, pool.activePlayerCount())
        val whileMovingSegments = playerViews(rootView)
            .mapNotNull { it.player?.currentMediaItem?.localConfiguration?.uri?.lastPathSegment }
            .toSet()
        assertEquals(setOf("drag_3.mp4", "drag_4.mp4"), whileMovingSegments)

        compose.runOnUiThread {
            drag.cancel()
            Snapshot.sendApplyNotifications()
        }
        advance(SETTLE_MS * 2)
        assertEquals(4, pool.activePlayerCount())
        val enteringPlayers = playerViews(rootView).mapNotNull { it.player }.filter {
            val seg = it.currentMediaItem?.localConfiguration?.uri?.lastPathSegment
            seg == "drag_5.mp4" || seg == "drag_6.mp4"
        }
        assertEquals(2, enteringPlayers.size)
        enteringPlayers.forEach { entering ->
            assertTrue(initialPlayers.any { it === entering })
        }
        pool.stopForViewer()
    }

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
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
            rootView = LocalView.current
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
                            keepLeaseWhileInactive = true,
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
