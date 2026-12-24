package com.theoriacodex.app.viewer

import androidx.navigation3.ui.NavDisplay
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import androidx.navigation3.runtime.NavEntry
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.animation.togetherWith
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.runtime.mutableStateOf
import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.components.TwoColumnProjectedPostStaggeredGrid
import com.theoriacodex.app.ui.components.RelatedPostsShelf
import com.theoriacodex.app.related.RelatedFeedEntry
import com.theoriacodex.app.related.RelatedFeedProjection
import com.theoriacodex.app.related.RelatedPostsRequest
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.theoriacodex.app.media.noMediaDurationStateForPost
import com.theoriacodex.app.ui.components.FeedCardEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerReturnTransitionTest {
    @get:Rule val compose = createComposeRule()
    private val postId = PostId(SourceKey.GELBOORU, "return")

    @Test fun `hide policies keep viewer posts until the return transition is released`() {
        val transition = ViewerReturnTransition()
        val post = com.theoriacodex.app.testing.testPost(sourcePostId = "return")
        var visible: List<Post> = emptyList()
        val viewer = ViewerPostRetention()
        transition.openedFrom("origin", post = postId)
        transition.retainPosts(viewer, setOf(post.id))
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides transition) {
                val retained = retainPostsUntilViewerCloses(emptySet())
                val filtered = com.theoriacodex.app.search.filterSearchResults(
                    listOf(post), com.theoriacodex.app.search.SearchVisibilityFilters(
                        hideLiked = true, hideSaved = true, hideWatched = true),
                    likedPostIds = setOf(post.id), savedPostIds = setOf(post.id), watchedPostIds = setOf(post.id),
                    retainedLikedPostIds = retained,
                )
                SideEffect { visible = filtered }
            }
        }
        compose.runOnIdle {
            assertEquals(listOf(post), visible)
            transition.begin(post.id)
        }
        compose.runOnIdle {
            assertEquals(listOf(post), visible)
            transition.releasePosts(viewer)
        }
        compose.runOnIdle { assertTrue(visible.isEmpty()) }
    }

    @Test fun `a Viewer that leaves releases only the posts it retained (ADR 0220)`() {
        val transition = ViewerReturnTransition()
        val leaving = ViewerPostRetention()
        val newer = ViewerPostRetention()
        val other = PostId(SourceKey.GELBOORU, "newer")
        transition.retainPosts(leaving, setOf(postId))
        transition.retainPosts(newer, setOf(postId, other))
        transition.retainPosts(leaving, setOf(postId))
        transition.releasePosts(leaving)
        assertEquals(setOf(postId, other), transition.retainedPostIds)

        transition.releasePosts(newer)
        assertTrue(transition.retainedPostIds.isEmpty())
    }

    @Test fun `an older Viewer's opening never ends a newer Viewer's (ADR 0220)`() {
        val transition = ViewerReturnTransition()
        transition.openedFrom("origin", Rect(0f, 0f, 10f, 10f), post = postId)
        val older = transition.origin
        transition.openedFrom("origin", Rect(0f, 0f, 20f, 20f), post = postId)
        transition.finishOpening(older)
        assertEquals(Rect(0f, 0f, 20f, 20f), transition.openingBounds)

        transition.finishOpening(transition.origin)
        assertEquals(null, transition.openingBounds)
    }

    @Test fun `a tap outside any return grid records no card to close into (ADR 0220)`() {
        val transition = ViewerReturnTransition()
        transition.openedFrom(gridId = null, post = postId)
        transition.begin(postId)
        assertEquals(null, transition.request)
    }

    @Test fun `media counts as settling from the start of a close until it lands`() {
        val transition = ViewerReturnTransition()
        transition.openedFrom("origin", post = postId)
        assertTrue(!transition.mediaSettling)
        transition.begin(postId)
        assertTrue(transition.mediaSettling)
        transition.finishLanding()
        assertTrue(!transition.mediaSettling)
    }

    @Test fun `only the originating grid and current post can supply a positioned target`() {
        val transition = ViewerReturnTransition()
        val target = Rect(10f, 200f, 210f, 500f)
        transition.openedFrom("origin", post = postId)
        transition.begin(postId)
        transition.recordBounds("other", postId, target)
        transition.positioned("other", postId)
        assertNull(transition.targetBounds)
        transition.recordBounds("origin", postId, target)
        assertNull(transition.targetBounds)
        transition.positioned("origin", postId)
        assertEquals(target, transition.targetBounds)
    }

    @Test fun `a target in a gap between visible cards is above the viewport`() {
        assertEquals(-1f, viewerReturnScrollDirection(targetIndex = 11, lastVisibleIndex = 14), 0f)
        assertEquals(1f, viewerReturnScrollDirection(targetIndex = 15, lastVisibleIndex = 14), 0f)
    }

    @Test fun `return geometry uses window coordinates and uniformly fills the destination crop`() {
        val source = Rect(20f, 40f, 1020f, 2040f)
        val target = Rect(120f, 640f, 420f, 940f)
        val start = viewerReturnGeometry(source, target, 0.5f, 0f)
        assertEquals(1f, start.scale)
        val end = viewerReturnGeometry(source, target, 0.5f, 1f)
        assertEquals(Rect(100f, 600f, 400f, 900f), end.crop)
        assertEquals(0.3f, end.scale, 0.001f)
        assertEquals(-250f, end.translationX, 0.001f)
        assertEquals(-250f, end.translationY, 0.001f)
        assertTrue(viewerReturnGeometry(source, null, null, 1f).scale.isFinite())
    }

    @Test fun `a fully visible card does not move the list`() {
        assertEquals(0f, viewerReturnRevealScroll(100, 300, 0, 1000))
        assertEquals(0f, viewerReturnRevealScroll(0, 1000, 0, 1000))
    }

    @Test fun `a card off screen or partly visible scrolls just inside the edge it crosses`() {
        assertEquals(-800f, viewerReturnRevealScroll(-800, 300, 0, 1000))
        assertEquals(-100f, viewerReturnRevealScroll(-100, 300, 0, 1000))
        assertEquals(200f, viewerReturnRevealScroll(900, 300, 0, 1000))
        assertEquals(1100f, viewerReturnRevealScroll(1800, 300, 0, 1000))
    }

    @Test fun `a card reached by scrolling rests on the edge it entered from`() {
        assertEquals(-100f, viewerReturnRevealScroll(600, 300, 0, 1000, arrivedFrom = 1f))
        assertEquals(400f, viewerReturnRevealScroll(400, 300, 0, 1000, arrivedFrom = -1f))
    }

    @Test fun `a card taller than the visible span aligns its top`() {
        assertEquals(-200f, viewerReturnRevealScroll(-200, 1400, 0, 1000))
        assertEquals(300f, viewerReturnRevealScroll(300, 1400, 0, 1000))
        assertEquals(300f, viewerReturnRevealScroll(300, 1400, 0, 1000, arrivedFrom = 1f))
    }

    @Test fun `a card under chrome padding is not visible`() {
        assertEquals(-70f, viewerReturnRevealScroll(50, 300, 120, 800))
        assertEquals(50f, viewerReturnRevealScroll(550, 300, 120, 800))
        assertEquals(0f, viewerReturnRevealScroll(120, 300, 120, 800))
    }

    @Test fun `fallback keeps media size and slides it below the viewport`() {
        val source = Rect(0f, 40f, 400f, 840f)
        val halfway = viewerReturnGeometry(source, null, 0.5f, 0.5f)
        assertEquals(1f, halfway.scale)
        assertEquals(Rect(0f, 0f, 400f, 800f), halfway.crop)
        assertEquals(0f, halfway.translationX)
        assertEquals(400f, halfway.translationY)
        assertEquals(800f, viewerReturnGeometry(source, null, 0.5f, 1f).translationY)
    }

    @Test fun `card corners interpolate with the crop and preserve square caption edges`() {
        val bounds = Rect(0f, 0f, 200f, 300f)
        val outline = Outline.Rounded(RoundRect(bounds, CornerRadius(12f)))
        val fullCard = viewerReturnCorners(outline, false)
        assertEquals(CornerRadius(6f), fullCard.roundRect(bounds, 0.5f).bottomLeftCornerRadius)
        assertEquals(CornerRadius.Zero, fullCard.roundRect(bounds, 0f).topLeftCornerRadius)
        val caption = viewerReturnCorners(outline, true)
        assertEquals(CornerRadius(12f), caption.roundRect(bounds, 1f).topRightCornerRadius)
        assertEquals(CornerRadius.Zero, caption.roundRect(bounds, 1f).bottomRightCornerRadius)
        val transition = ViewerReturnTransition()
        transition.openedFrom("feed", bounds, corners = fullCard, post = postId)
        assertEquals(fullCard, transition.openingCorners)
        transition.begin(postId)
        transition.recordBounds("feed", postId, bounds, corners = caption)
        transition.positioned("feed", postId)
        assertEquals(caption, transition.targetCorners)
    }

    @Test fun `grid return leaves a fully visible card where it was`() {
        val result = gridReturn(target = 2, scrolledPx = 0f)
        assertEquals(result.before, result.target)
    }

    @Test fun `grid return scrolls a card cut off at the bottom just on screen`() {
        val result = gridReturn(target = 8, scrolledPx = 0f)
        assertEquals(result.viewport.bottom, result.target.bottom, 2f)
    }

    @Test fun `grid return scrolls a card cut off at the top just on screen`() {
        val result = gridReturn(target = 2, scrolledPx = 200f)
        assertEquals(result.viewport.top, result.target.top, 2f)
    }

    @Test fun `grid return scrolls the minimum to a post below the viewport`() {
        val result = gridReturn(target = 40, scrolledPx = 0f)
        assertEquals(result.viewport.bottom, result.target.bottom, 2f)
    }

    @Test fun `grid return scrolls the minimum to a post above the viewport`() {
        val result = gridReturn(target = 2, scrolledPx = 3000f)
        assertEquals(result.viewport.top, result.target.top, 2f)
    }

    @Test fun `FYP projected grid scrolls the minimum past inserted shelves`() {
        val result = gridReturn(target = 40, scrolledPx = 0f, projected = true)
        assertEquals(result.viewport.bottom, result.target.bottom, 2f)
    }

    private data class GridReturn(val viewport: Rect, val before: Rect?, val target: Rect)

    private fun gridReturn(target: Int, scrolledPx: Float, projected: Boolean = false): GridReturn {
        val transition = ViewerReturnTransition()
        val posts = (0..60).map { index -> post(index.toString()) }
        val cardBounds = mutableMapOf<PostId, Rect>()
        var origin: String? = null
        var viewport = Rect.Zero
        val feed = ViewerReturnTestFeed()
        lateinit var state: LazyStaggeredGridState
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides transition) {
                feed.Content {
                    state = rememberLazyStaggeredGridState()
                    val card: @Composable (Int, Post) -> Unit = { _, post ->
                        val gridId = LocalViewerReturnGrid.current
                        origin = gridId
                        Box(Modifier.fillMaxWidth().height(140.dp).onGloballyPositioned {
                            cardBounds[post.id] = it.boundsInWindow(clipBounds = false)
                            transition.recordBounds(gridId, post.id, it.boundsInWindow(clipBounds = false))
                        })
                    }
                    val modifier = Modifier.height(600.dp).onGloballyPositioned { viewport = it.boundsInWindow() }
                    val entries = posts.mapIndexed { index, post -> RelatedFeedEntry.PostEntry(post, index, index) }
                        .toMutableList<RelatedFeedEntry>()
                    if (projected) {
                        entries.add(5, RelatedFeedEntry.ShelfEntry(
                            RelatedPostsUiState.Loading(RelatedPostsRequest(posts[4], 4, 1)),
                        ))
                    }
                    TwoColumnProjectedPostStaggeredGrid(
                        RelatedFeedProjection(entries), state, modifier,
                        postContent = { index, post -> card(index, post) },
                        shelfContent = { Box(Modifier.fillMaxWidth().height(180.dp)) },
                    )
                }
            }
        }
        compose.waitForIdle()
        if (scrolledPx != 0f) compose.runOnIdle { state.dispatchRawDelta(scrolledPx) }
        compose.waitForIdle()
        val targetId = posts[target].id
        val before = compose.runOnIdle {
            transition.openedFrom(origin, post = postId)
            cardBounds.remove(targetId)?.takeIf { it.overlaps(viewport) }
        }
        feed.closeViewerOnto(compose, transition, targetId)
        return compose.runOnIdle {
            GridReturn(viewport, before, requireNotNull(transition.targetBounds) { "The return must land on its card" })
        }
    }

    @Test fun `navigation expands from the card and retains media until return completes`() {
        val returning = ViewerReturnTransition()
        val navigation = mutableStateListOf(FEED)
        var progress = 0f
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides returning) {
                ScreenHost(navigation, { Box(Modifier.fillMaxSize().testTag("source feed")) }) {
                    val value = rememberViewerReturnProgress().value
                    SideEffect { progress = value }
                    Box(Modifier.fillMaxSize().testTag("returning media"))
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val origin = Rect(20f, 200f, 220f, 500f)
        compose.runOnIdle {
            returning.openedFrom("feed", origin, post = postId)
            navigation += VIEWER
        }
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(96)
        compose.onNodeWithTag("source feed").assertExists()
        compose.onNodeWithTag("returning media").assertExists()
        compose.runOnIdle {
            assertEquals(origin, returning.openingBounds)
            assertTrue("Opening should be partway from card to fullscreen: $progress", progress > 0f && progress < 1f)
        }
        val openingMidpoint = progress
        compose.mainClock.advanceTimeBy(96)
        compose.runOnIdle { assertTrue(progress < openingMidpoint) }
        compose.mainClock.advanceTimeBy(240)
        compose.runOnIdle {
            assertEquals(0f, progress, 0.001f)
            assertNull(returning.openingBounds)
        }
        compose.onNodeWithTag("source feed").assertDoesNotExist()
        compose.runOnIdle {
            returning.openedFrom("feed", post = postId)
            returning.begin(postId)
            returning.recordBounds("feed", postId, Rect(0f, 200f, 200f, 500f))
            returning.positioned("feed", postId)
            navigation -= VIEWER
        }
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(160)
        compose.onNodeWithTag("returning media").assertExists()
        compose.runOnIdle { assertTrue("Return should be in motion: $progress", progress > 0f && progress < 1f) }
        compose.mainClock.advanceTimeBy(240)
        compose.runOnIdle { assertEquals(1f, progress, 0.001f) }
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithTag("returning media").assertDoesNotExist()
    }

    @Test fun `a card origin belongs only to the launch of the card that was tapped (ADR 0220)`() {
        val other = PostId(SourceKey.GELBOORU, "other")
        val abandoned = ViewerReturnTransition()
        abandoned.openedFrom("grid", Rect(0f, 0f, 40f, 50f), post = postId)
        abandoned.launching(listOf(other), ViewerLaunchTarget.NewRoot)
        abandoned.begin(other)
        assertNull(abandoned.openingBounds)
        assertNull(abandoned.request)

        val launched = ViewerReturnTransition()
        launched.openedFrom("grid", Rect(0f, 0f, 40f, 50f), post = postId)
        launched.launching(listOf(other, postId), ViewerLaunchTarget.NewRoot)
        launched.launching(listOf(other), ViewerLaunchTarget.OverRoot)
        launched.begin(postId)
        assertEquals("grid", launched.request?.gridId)

        launched.launching(listOf(postId), ViewerLaunchTarget.NewRoot)
        launched.begin(postId)
        assertNull(launched.request)
    }

    @Test fun `only the Viewer a tapped card opened plays its opening (ADR 0220)`() {
        val transition = ViewerReturnTransition()
        transition.openedFrom("feed", Rect(20f, 200f, 220f, 500f), post = postId)
        assertNull(transition.openingFor("already open"))
        transition.adopt("opened")
        assertEquals(transition.origin, transition.openingFor("opened"))
    }

    @Test fun `an opening another composition already ended still reaches fullscreen (ADR 0220)`() {
        val transition = ViewerReturnTransition()
        transition.openedFrom("feed", Rect(20f, 200f, 220f, 500f), post = postId)
        var progress = 1f
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides transition) {
                val value = rememberViewerReturnProgress().value
                SideEffect {
                    progress = value
                    transition.finishOpening(transition.origin)
                }
            }
        }
        compose.waitForIdle()
        assertEquals(0f, progress, 0.001f)
    }

    @Test fun `a Viewer opened without a card leaves in one frame when it closes (ADR 0220)`() {
        val returning = ViewerReturnTransition()
        val navigation = mutableStateListOf(FEED)
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides returning) {
                ScreenHost(navigation, { Box(Modifier.fillMaxSize()) }) { Box(Modifier.fillMaxSize().testTag("viewer")) }
            }
        }
        compose.runOnIdle { navigation += VIEWER }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            returning.begin(postId)
            assertNull(returning.request)
            navigation -= VIEWER
        }
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithTag("viewer").assertDoesNotExist()
    }

    @Test fun `a Viewer shown again while another Viewer returns to its card stays open (ADR 0220)`() {
        val transition = ViewerReturnTransition()
        val actions = mutableListOf<ViewerAction>()
        val state = ViewerTestState(createViewerUiState(ViewerSessionIdentity("covered"), listOf(com.theoriacodex.app.testing.testPost())))
        lateinit var back: OnBackPressedDispatcher
        transition.openedFrom("creator", post = postId)
        transition.adopt("second")
        transition.begin(postId, "second")
        compose.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            CompositionLocalProvider(LocalViewerReturnTransition provides transition, LocalViewerEntryId provides "first") {
                MaterialTheme { ViewerScreen(uiState = state.value, chrome = state.chrome, host = ViewerScreenHost(onAction = { actions += it })) }
            }
        }
        compose.waitForIdle()
        assertNotNull(transition.request)
        compose.onNodeWithContentDescription("Back").assertExists()
        compose.runOnUiThread { back.onBackPressed() }
        compose.waitForIdle()
        assertTrue("Back must close the Viewer that is shown", ViewerAction.PrepareDismiss in actions)
    }

    @Test fun `related return positions both the offscreen shelf and its offscreen card`() {
        val transition = ViewerReturnTransition()
        val related = (0..20).map { post("related-$it") }
        val target = related[15]
        val seed = post("seed")
        val loaded = RelatedPostsUiState.Loaded(RelatedPostsRequest(seed, 29, 1), related)
        val regular = listOf(target) + (1..60).map { post("regular-$it") }
        val entries = regular.mapIndexed { index, post -> RelatedFeedEntry.PostEntry(post, index, index) }.toMutableList<RelatedFeedEntry>()
        entries.add(30, RelatedFeedEntry.ShelfEntry(loaded))
        val projection = RelatedFeedProjection(entries)
        var origin: String? = null
        var viewport = Rect.Zero
        val environment = FeedCardEnvironment(
            null, mutableStateOf(emptySet()), mutableStateOf(emptyMap()), noMediaDurationStateForPost, {}, { _, _ -> }, { _, _ -> },
        )
        compose.setContent {
            CompositionLocalProvider(LocalViewerReturnTransition provides transition) {
                TwoColumnProjectedPostStaggeredGrid(
                    projection, rememberLazyStaggeredGridState(),
                    Modifier.height(600.dp).onGloballyPositioned { viewport = it.boundsInWindow() },
                    postContent = { _, post ->
                        val gridId = LocalViewerReturnGrid.current
                        origin = gridId
                        Box(Modifier.fillMaxWidth().height(140.dp).onGloballyPositioned {
                            transition.recordBounds(gridId, post.id, it.boundsInWindow(clipBounds = false))
                        })
                    },
                    shelfContent = {
                        RelatedPostsShelf(
                            state = loaded, posts = related,
                            environment = environment,
                            onOpenPost = { _, _ -> }, onLongPress = {}, onDismiss = {},
                            onRetry = {}, onPreviousPage = {}, onNextPage = {},
                        )
                    },
                )
            }
        }
        compose.runOnIdle {
            transition.openedFrom(origin, shelfId = ViewerReturnShelfId.Related(seed.id), post = postId)
            transition.begin(target.id)
        }
        compose.waitForIdle()
        compose.runOnIdle {
            val bounds = requireNotNull(transition.targetBounds) { "The related card must replace the fallback" }
            assertTrue("Shelf media should be fully visible horizontally: $bounds in $viewport",
                bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f)
            assertTrue("Shelf media should be fully visible: $bounds in $viewport",
                bounds.top >= viewport.top && bounds.bottom <= viewport.bottom)
        }
    }

    @Test fun `shelf target waits for both axes and ignores a duplicate regular card`() {
        val transition = ViewerReturnTransition()
        val shelf = ViewerReturnShelfId.Related(post("seed").id)
        val bounds = Rect(20f, 100f, 220f, 400f)
        transition.openedFrom("feed", shelfId = shelf, post = postId)
        transition.begin(postId)
        transition.recordBounds("feed", postId, bounds)
        transition.positioned("feed", postId)
        assertNull(transition.targetBounds)
        transition.recordBounds("feed", postId, bounds, shelf)
        assertNull(transition.targetBounds)
        transition.shelfPositioned("feed", postId, shelf)
        assertEquals(bounds, transition.targetBounds)
    }

    private fun post(id: String) = Post(
        id = PostId(SourceKey.GELBOORU, id), preview = ImageRef(url = null, localPath = null, mime = null), full = null,
        pageUrl = null, width = 800, height = 1000, canonicalTags = emptyList(), rawTags = emptyList(),
        authorName = null, createdAtEpochMs = null,
    )
}

private const val FEED = "feed"
private const val VIEWER = "viewer"

@Composable
private fun ScreenHost(screens: SnapshotStateList<String>, feed: @Composable () -> Unit, viewer: @Composable () -> Unit) {
    val still: AnimatedContentTransitionScope<*>.() -> ContentTransform = { EnterTransition.None togetherWith ExitTransition.None }
    NavDisplay(screens, onBack = { screens.removeAt(screens.lastIndex) }, transitionSpec = still, popTransitionSpec = still) { screen ->
        NavEntry(screen) {
            if (screen == FEED) return@NavEntry feed()
            ViewerReturnLifetime(LocalNavAnimatedContentScope.current) { true }
            viewer()
        }
    }
}
