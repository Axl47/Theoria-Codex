package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.ui.backstack.AppBackStack
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class TabSwipeCommitTest {
    @get:Rule val compose = createComposeRule()

    private fun slowDrag(fraction: Float, from: Int = 0, forYouGrid: Boolean = false): Int {
        lateinit var pager: PagerState
        compose.setContent {
            pager = rememberPagerState(initialPage = from, pageCount = { 3 })
            HorizontalPager(
                pager, Modifier.fillMaxSize().testTag("tabs"),
                userScrollEnabled = tabSwipeEnabled(pager.settledPage, forYouGrid),
                flingBehavior = topLevelPagerFling(pager),
            ) {
                Box(Modifier.fillMaxSize().clickable { taps++ })
            }
        }
        compose.onNodeWithTag("tabs").performTouchInput {
            val start = Offset(width * 0.9f, height / 2f)
            down(start)
            moveTo(start - Offset(width * fraction, 0f))
            advanceEventTime(300)
            moveBy(Offset.Zero)
            advanceEventTime(300)
            up()
        }
        compose.waitForIdle()
        return pager.currentPage
    }

    private var taps = 0

    @Test fun `a slow drag past the commit point changes tab`() = assertEquals(1, slowDrag(0.28f))

    @Test fun `a slow drag short of the commit point stays`() = assertEquals(0, slowDrag(0.05f))

    @Test fun `a sideways drag on For You's deck never changes tab`() =
        assertEquals(FOR_YOU, slowDrag(0.6f, from = FOR_YOU))

    @Test fun `For You's grid swipes like the other tabs, so a drag there is not a tap`() {
        assertEquals(FOR_YOU + 1, slowDrag(0.6f, from = FOR_YOU, forYouGrid = true))
        assertEquals(0, taps)
    }

    private companion object {
        val FOR_YOU = TopLevelDestination.ForYou.ordinal
    }

    @Test fun `a jump to a tab ends a swipe already under way, so its tab is the one that shows (ADR 0190)`() {
        lateinit var home: HomeNavigation
        compose.setContent {
            val pager = rememberPagerState { TopLevelDestination.entries.size }
            home = HomeNavigation(AppBackStack(), remember { mutableStateOf(TopLevelDestination.Search.route) }, pager, rememberCoroutineScope())
            HorizontalPager(pager, Modifier.fillMaxSize().testTag("tabs"), flingBehavior = topLevelPagerFling(pager)) { Box(Modifier.fillMaxSize()) }
        }
        val tabs = compose.onNodeWithTag("tabs")
        tabs.performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(-width * 0.05f, 0f)) }
        }
        compose.runOnIdle { home.showTab(TopLevelDestination.Library) }
        tabs.performTouchInput {
            repeat(3) { moveBy(Offset(-width * 0.05f, 0f)) }
            up()
        }
        compose.runOnIdle { assertEquals(TopLevelDestination.Library.ordinal to 0f, home.pagerState.run { currentPage to currentPageOffsetFraction }) }
    }
}
