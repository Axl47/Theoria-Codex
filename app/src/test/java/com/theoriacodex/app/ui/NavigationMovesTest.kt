package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.ROUTE_SHARED_CONSUMED
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.app.series.extensionsArguments
import com.theoriacodex.app.series.seriesArguments
import com.theoriacodex.app.series.sharedExtensionsArguments
import com.theoriacodex.app.series.sharedFocus
import com.theoriacodex.app.series.sharedSeriesArguments
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NavigationMovesTest {
    @get:Rule val compose = createComposeRule()

    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/manga/1")
    private val moved = SeriesId(SourceKey.parseOrThrow("custom_mihon_2"), "/manga/2")
    private val chapterTwo = SharedEntryFocus(entryNumber = 2f)
    private lateinit var navigation: NavHostController
    private lateinit var pager: PagerState
    private lateinit var scope: CoroutineScope

    @Before fun showScreens() {
        compose.setContent {
            navigation = rememberNavController()
            pager = rememberPagerState { TopLevelDestination.entries.size }
            scope = rememberCoroutineScope()
            TheoriaScreenHost(navigation, AppRoute.Home) {
                composable(AppRoute.Home) { HorizontalPager(pager) { Box(Modifier.fillMaxSize()) } }
                listOf(AppRoute.Viewer, AppRoute.CreatorProfile, AppRoute.Settings).forEach { route -> composable(route) {} }
                composable(AppRoute.Series, seriesArguments) {}
                composable(AppRoute.SharedSeries, sharedSeriesArguments) {}
                composable(AppRoute.Extensions, extensionsArguments) {}
                composable(AppRoute.SharedExtensions, sharedExtensionsArguments) {}
            }
        }
        compose.waitForIdle()
    }

    @Test fun `a creator opened from its own feed's Viewer takes that Viewer's and the old page's place`() {
        go(AppRoute.CreatorProfile, AppRoute.Viewer)
        move { openCreatorPage(closingViewer = true) }
        assertStack(AppRoute.Home, AppRoute.CreatorProfile)
    }

    @Test fun `a creator opened from any other Viewer keeps it underneath`() {
        go(AppRoute.Viewer)
        move { openCreatorPage(closingViewer = false) }
        assertStack(AppRoute.Home, AppRoute.Viewer, AppRoute.CreatorProfile)
    }

    @Test fun `closing the Viewers stops at the screen under the run`() {
        go(AppRoute.Viewer, AppRoute.CreatorProfile, AppRoute.Viewer, AppRoute.Viewer)
        move { closeViewers() }
        assertStack(AppRoute.Home, AppRoute.Viewer, AppRoute.CreatorProfile)
    }

    @Test fun `Extensions opened twice is one screen, and a named extension gets its own`() {
        move { openExtensionsPage(null, null) }
        val opened = top().id
        move { openExtensionsPage(ExtensionsSubpage.REPOS, null) }
        assertEquals(opened, top().id)
        assertEquals("REPOS", top().arguments?.getString("page"))
        move { openExtensionsPage(null, "extension") }
        move { openExtensionsPage(null, "another") }
        assertStack(AppRoute.Home, AppRoute.Extensions, AppRoute.SharedExtensions, AppRoute.SharedExtensions)
        assertEquals("another", top().arguments?.getString("extension"))
    }

    @Test fun `a shared repository replaces the Extensions screen on top`() {
        move { openExtensionsPage(null, null) }
        val opened = top().id
        move { openSharedRepoPage("https://repo.example") }
        assertStack(AppRoute.Home, AppRoute.SharedExtensions)
        assertNotEquals(opened, top().id)
        assertEquals("https://repo.example", top().arguments?.getString("addRepo"))
    }

    @Test fun `the same shared series link changes nothing until its highlight is used`() {
        move { openSharedSeriesPage(id, chapterTwo, "https://web.example") }
        val opened = top()
        move { openSharedSeriesPage(id, chapterTwo, "https://web.example") }
        assertSame(opened, top())
        move {
            opened.savedStateHandle[ROUTE_SHARED_CONSUMED] = true
            openSharedSeriesPage(id, chapterTwo, "https://web.example")
        }
        assertStack(AppRoute.Home, AppRoute.SharedSeries)
        assertNotEquals(opened.id, top().id)
    }

    @Test fun `another chapter's link replaces the page, and another series stacks on it`() {
        move { openSharedSeriesPage(id, chapterTwo, null) }
        move { openSharedSeriesPage(id, SharedEntryFocus(entryNumber = 3f), null) }
        assertStack(AppRoute.Home, AppRoute.SharedSeries)
        assertEquals(3f, top().arguments?.sharedFocus()?.entryNumber)
        move { openSharedSeriesPage(moved, null, null) }
        assertStack(AppRoute.Home, AppRoute.SharedSeries, AppRoute.SharedSeries)
        assertNull(top().arguments?.sharedFocus())
    }

    @Test fun `a moved series takes its page's place only while that page is on top`() {
        move { navigate(AppRoute.series(id)) }
        val page = top()
        go(AppRoute.Viewer)
        move { replaceSeriesPage(page, moved, null) }
        assertStack(AppRoute.Home, AppRoute.Series, AppRoute.Viewer)
        move { popBackStack() }
        move { replaceSeriesPage(page, moved, null) }
        assertStack(AppRoute.Home, AppRoute.Series)
        assertEquals(moved.address, top().arguments?.getString("address"))
    }

    @Test fun `going to a tab from any depth returns to the same Home`() {
        val home = top().id
        go(AppRoute.Settings, AppRoute.Viewer)
        move { returnHome() }
        assertStack(AppRoute.Home)
        assertEquals(home, top().id)
    }

    @Test fun `a tab tapped while a screen slides over Home returns to Home on that tab`() {
        go(AppRoute.Settings)
        compose.runOnIdle { scope.launch { navigateTopLevelDestination(navigation, pager, TopLevelDestination.Library) } }
        compose.waitForIdle()
        assertStack(AppRoute.Home)
        assertEquals(TopLevelDestination.Library.ordinal, pager.currentPage)
    }

    private fun top(): NavBackStackEntry = navigation.currentBackStackEntry!!

    private fun go(vararg routes: String) = routes.forEach { route -> move { navigate(route) } }

    private fun move(action: NavHostController.() -> Unit) {
        compose.runOnIdle { navigation.action() }
        compose.waitForIdle()
    }

    private fun assertStack(vararg routes: String) =
        assertEquals(routes.toList(), navigation.currentBackStack.value.mapNotNull { it.destination.route })
}
