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
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.LocalTabShown
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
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
class FeedLookaheadWindowsTest {
    @get:Rule val compose = createComposeRule()

    private val posts = List(40) { index ->
        testPost(source = SourceKey.GELBOORU, sourcePostId = "$index", full = ImageRef("https://cdn.example/clip_$index.mp4", null, "video/mp4"))
    }
    private val grid = LazyStaggeredGridState()
    private val windows = mutableListOf<List<String>?>()
    private var tabShown by mutableStateOf(true)
    private val metered = MutableStateFlow(false)
    private lateinit var scope: CoroutineScope

    @Test fun `a fling publishes no window until it lands, then the cards just past the screen (ADR 0262)`() {
        show()
        compose.runOnIdle { assertEquals(cardsAfterScreen(), windows.last()) }
        val beforeFling = windows.size

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { scope.launch { grid.animateScrollBy(FLING_PX, tween(FLING_MS)) } }
        compose.mainClock.advanceTimeBy(FLING_MS / 2L)
        compose.runOnIdle { assertTrue("$windows", grid.isScrollInProgress && windows.last() == null) }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.runOnIdle {
            assertTrue("$windows", windows.subList(beforeFling, windows.lastIndex).all { it == null })
            assertEquals(cardsAfterScreen(), windows.last())
        }
    }

    @Test fun `a metered network publishes no window, and Wi-Fi brings it back without a scroll (ADR 0262)`() {
        show()
        compose.runOnIdle { metered.value = true }
        compose.runOnIdle { assertEquals(null, windows.last()) }

        compose.runOnIdle { metered.value = false }

        compose.runOnIdle { assertEquals(cardsAfterScreen(), windows.last()) }
    }

    @Test fun `a feed in a tab that is not shown publishes no window (ADR 0262)`() {
        show()
        compose.runOnIdle { tabShown = false }
        compose.runOnIdle { assertEquals(null, windows.last()) }

        compose.runOnIdle { tabShown = true }

        compose.runOnIdle { assertEquals(cardsAfterScreen(), windows.last()) }
    }

    private fun show() {
        compose.setContent {
            scope = rememberCoroutineScope()
            CompositionLocalProvider(LocalTabShown provides { tabShown }) {
                LazyVerticalStaggeredGrid(StaggeredGridCells.Fixed(1), Modifier.width(360.dp).height(400.dp), grid) {
                    items(posts.size) { Box(Modifier.height(150.dp)) }
                }
                FeedLookaheadWindows(posts, grid, metered) { window -> windows += window?.map { it.location.substringAfterLast('/') } }
            }
        }
        compose.waitForIdle()
    }

    private fun cardsAfterScreen(): List<String> {
        val last = grid.layoutInfo.visibleItemsInfo.maxOf { it.index }
        return (last + 1..last + 4).map { "clip_$it.mp4" }
    }
}

private const val FLING_PX = 3_000f
private const val FLING_MS = 600
