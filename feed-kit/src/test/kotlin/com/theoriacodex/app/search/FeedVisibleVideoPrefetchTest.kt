package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.LocalTabShown
import com.theoriacodex.app.ui.components.LocalFeedViewport
import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.components.rememberFeedViewport
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.app.viewer.FIRST_SCREEN_PREFETCH_CARDS
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerReturnTransition
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedVisibleVideoPrefetchTest {
    @get:Rule val compose = createComposeRule()

    private val videoPosts = List(20) { index ->
        testPost(source = SourceKey.RULE34VIDEO, sourcePostId = "$index", full = ImageRef("https://cdn.example/clip_$index.mp4", null, "video/mp4"))
    }
    private val stillPosts = List(6) { index ->
        testPost(source = SourceKey.GELBOORU, sourcePostId = "still_$index", full = ImageRef("https://cdn.example/still_$index.jpg", null, "image/jpeg"))
    }
    private val grid = LazyStaggeredGridState()
    private val emissions = mutableListOf<List<String>?>()
    private var entries by mutableStateOf<List<Post?>>(videoPosts)
    private var tabShown by mutableStateOf(true)
    private var scrollReady by mutableStateOf(true)
    private val watch = mutableStateOf(PostWatchPresentation())
    private val viewerReturn = ViewerReturnTransition()
    private lateinit var scope: CoroutineScope

    @Test
    fun `a standing feed emits only the exact visible video cards on initial placement before the next frame and never cards below the fold (ADR 0271)`() {
        var emittedDuringPlacement = false
        compose.mainClock.autoAdvance = false
        compose.setContent {
            scope = rememberCoroutineScope()
            CompositionLocalProvider(
                LocalTabShown provides { tabShown },
                LocalViewerReturnTransition provides viewerReturn,
            ) {
                ProvideFeedMotion(grid) {
                    val onPlaced = rememberFeedVisibleVideoRequests(entries, grid) { requests ->
                        emissions += requests?.map { it.location.substringAfterLast('/') }
                    }
                    LazyVerticalStaggeredGrid(
                        StaggeredGridCells.Fixed(1),
                        Modifier.width(360.dp).height(400.dp).onPlaced {
                            val before = emissions.size
                            onPlaced()
                            if (emissions.size > before) emittedDuringPlacement = true
                        },
                        grid,
                    ) {
                        items(entries.size) { Box(Modifier.height(150.dp)) }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.runOnIdle {
            assertTrue("Expected visible requests to publish synchronously in onPlaced on Frame 0", emittedDuringPlacement)
            val expected = visibleNames()
            assertTrue("Expected fewer than all posts visible", expected.size in 1..FIRST_SCREEN_PREFETCH_CARDS)
            assertEquals(expected, emissions.last())
        }
    }

    @Test
    fun `a fling stops visible prefetch until the feed rests, then emits the newly visible cards (ADR 0271)`() {
        show()
        val beforeFling = emissions.size

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { scope.launch { grid.animateScrollBy(FLING_PX, tween(FLING_MS)) } }
        compose.mainClock.advanceTimeBy(FLING_MS / 2L)
        compose.runOnIdle { assertTrue("$emissions", grid.isScrollInProgress && emissions.last() == null) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.runOnIdle {
            assertTrue("$emissions", emissions.subList(beforeFling, emissions.lastIndex).any { it == null })
            assertEquals(visibleNames(), emissions.last())
        }
    }

    @Test
    fun `a hidden tab or settling Viewer return suppresses visible video prefetch until ready (ADR 0271)`() {
        show()
        compose.runOnIdle { tabShown = false }
        compose.runOnIdle { assertEquals(null, emissions.last()) }

        compose.runOnIdle { tabShown = true }
        compose.runOnIdle { assertEquals(visibleNames(), emissions.last()) }

        compose.runOnIdle {
            val id = videoPosts.first().id
            viewerReturn.openedFrom(gridId = "g", post = id)
            viewerReturn.begin(id)
        }
        compose.runOnIdle { assertEquals(null, emissions.last()) }

        compose.runOnIdle { viewerReturn.finishLanding() }
        compose.runOnIdle { assertEquals(visibleNames(), emissions.last()) }
    }

    @Test
    fun `the first request skips temporary rows and the unwatched first page of a gallery (ADR 0269)`() {
        val gallery = videoPosts[8].copy(media = listOfNotNull(videoPosts[8].full, videoPosts[9].full), mediaCount = 2)
        entries = emptyList()
        show()
        compose.runOnIdle { entries = List(8) { null } }
        compose.runOnIdle {
            scrollReady = false
            entries = videoPosts.take(8) + gallery + videoPosts.drop(10)
        }
        compose.runOnIdle {
            scope.launch { grid.scrollToItem(8) }
            watch.value = PostWatchPresentation(loaded = false)
        }
        compose.runOnIdle { scrollReady = true }
        compose.runOnIdle {
            assertTrue(emissions.filterNotNull().isEmpty())
            val last = ReadingPosition(gallery.id, RecentPostSection.WATCHED, 2, 1L)
            watch.value = PostWatchPresentation(positions = mapOf(gallery.id to last))
        }
        compose.runOnIdle {
            assertEquals(listOf("clip_9.mp4", "clip_10.mp4", "clip_11.mp4"), emissions.filterNotNull().single())
        }
    }

    @Test
    fun `clearing posts to empty or switching to stills stops previous heads (ADR 0271)`() {
        entries = emptyList()
        show()
        compose.runOnIdle { assertEquals(listOf(null), emissions) }

        compose.runOnIdle { entries = videoPosts }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(visibleNames(), emissions.last()) }

        compose.runOnIdle { entries = emptyList() }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(null, emissions.last()) }

        compose.runOnIdle { entries = videoPosts }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(visibleNames(), emissions.last()) }

        compose.runOnIdle { entries = stillPosts }
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(emptyList<String>(), emissions.last()) }
    }

    private fun show() {
        compose.setContent {
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalPostWatchPresentation provides watch) {
                Grid()
            }
        }
        compose.waitForIdle()
    }

    @androidx.compose.runtime.Composable
    private fun Grid() {
        CompositionLocalProvider(
            LocalFeedViewport provides rememberFeedViewport(scrollReady),
            LocalTabShown provides { tabShown },
            LocalViewerReturnTransition provides viewerReturn,
        ) {
            ProvideFeedMotion(grid) {
                val onPlaced = rememberFeedVisibleVideoRequests(entries, grid) { requests ->
                    emissions += requests?.map { it.location.substringAfterLast('/') }
                }
                LazyVerticalStaggeredGrid(
                    StaggeredGridCells.Fixed(1),
                    Modifier.width(360.dp).height(400.dp).onPlaced { onPlaced() },
                    grid,
                ) {
                    items(entries.size) { Box(Modifier.height(150.dp)) }
                }
            }
        }
    }

    private fun visibleNames(): List<String> = grid.layoutInfo.visibleItemsInfo
        .map { it.index }
        .take(FIRST_SCREEN_PREFETCH_CARDS)
        .map { "clip_$it.mp4" }
}

private const val FLING_PX = 1_500f
private const val FLING_MS = 600
