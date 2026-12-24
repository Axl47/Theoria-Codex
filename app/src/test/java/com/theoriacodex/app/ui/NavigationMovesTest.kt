package com.theoriacodex.app.ui

import com.theoriacodex.domain.model.CreatorProfile
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import com.theoriacodex.app.ui.backstack.visitStart
import com.theoriacodex.app.settings.SettingsPage
import com.theoriacodex.app.settings.SettingsLink
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModel
import com.theoriacodex.app.series.SeriesPageLink
import com.theoriacodex.app.testing.TestScreenHost
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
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
    private val creator = CreatorProfile(SourceKey.PIXIV, "artist", "1")
    private val navigation = AppBackStack()

    @Test fun `a creator opened from its own feed's Viewer takes that Viewer's and the old page's place`() {
        go(AppScreen.Creator(creator.copy(profileId = "2")), AppScreen.Viewer)
        move { openCreatorPage(creator, closingViewer = true) }
        assertStack(AppScreen.Home, AppScreen.Creator(creator))
    }

    @Test fun `a creator opened from any other Viewer keeps it underneath`() {
        go(AppScreen.Viewer)
        move { openCreatorPage(creator, closingViewer = false) }
        assertStack(AppScreen.Home, AppScreen.Viewer, AppScreen.Creator(creator))
    }

    @Test fun `closing the Viewers stops at the screen under the run`() {
        go(AppScreen.Viewer, AppScreen.Creator(creator), AppScreen.Viewer, AppScreen.Viewer)
        move { closeViewers() }
        assertStack(AppScreen.Home, AppScreen.Viewer, AppScreen.Creator(creator))
    }

    @Test fun `each Extensions page is a screen, and the one on top is not opened again`() {
        repeat(2) { move { openExtensionsPage(null, null) } }
        repeat(2) { move { openExtensionsPage(ExtensionsSubpage.REPOS, null) } }
        repeat(2) { move { openExtensionsPage(null, "extension") } }
        assertStack(AppScreen.Home, AppScreen.Extensions(), AppScreen.Extensions(ExtensionsSubpage.REPOS), AppScreen.Extensions(extension = "extension"))
    }

    @Test fun `each Settings page is a screen, and Sites stays put while one of its pages is on top`() {
        repeat(2) { move { openSettingsPage(SettingsLink()) } }
        repeat(2) { move { openSettingsPage(SettingsLink(SettingsPage.SITES)) } }
        go(AppScreen.SiteForm)
        move { openSettingsPage(SettingsLink(SettingsPage.SITES)) }
        assertStack(AppScreen.Home, AppScreen.Settings(), AppScreen.Settings(SettingsPage.SITES), AppScreen.SiteForm)
    }

    @Test fun `a site to add opens its form over Sites in one move, and stays on a form already open`() {
        repeat(2) { move { openSiteSetupPage() } }
        assertStack(AppScreen.Home, AppScreen.Settings(SettingsPage.SITES), AppScreen.SiteForm)
    }

    @Test fun `pages of one visit share its first screen, and a shared repository or another visit starts its own (ADR 0350)`() {
        fun visit() = top().visitStart.screen
        val list = AppScreen.Extensions()
        go(list, AppScreen.Extensions(ExtensionsSubpage.REPOS), AppScreen.Extensions(ExtensionsSubpage.BROWSE))
        assertEquals(list, visit())
        val shared = AppScreen.Extensions(ExtensionsSubpage.REPOS, addRepo = "https://repo.example")
        go(shared, AppScreen.Extensions(ExtensionsSubpage.BROWSE))
        assertEquals(shared, visit())
        val second = AppScreen.Extensions(extension = "extension")
        go(AppScreen.Series(id), second)
        assertEquals(second, visit())
        val sites = AppScreen.Settings(SettingsPage.SITES)
        go(AppScreen.Settings(), sites, AppScreen.BuiltInSite(SourceKey.PIXIV), AppScreen.SiteForm)
        assertEquals(sites, visit())
    }

    @Test fun `a visit keeps its data owner until its first screen closes (ADR 0350)`() {
        val owners = mutableMapOf<AppScreen, VisitData>()
        compose.setContent {
            TestScreenHost(navigation) { if (it.screen is AppScreen.Extensions) owners[it.screen] = viewModel(rememberVisitOwner(it)) { VisitData() } }
        }
        val list = AppScreen.Extensions()
        val repos = AppScreen.Extensions(ExtensionsSubpage.REPOS)
        listOf(list, repos).forEach { screen -> compose.runOnIdle { go(screen) } }
        compose.waitForIdle()
        val data = owners.getValue(list)
        assertSame(data, owners.getValue(repos))
        compose.runOnIdle { move { pop() } }
        compose.waitForIdle()
        assertFalse(data.closed)
        compose.runOnIdle { move { pop() } }
        compose.waitForIdle()
        assertTrue(data.closed)
    }

    @Test fun `a shared repository replaces the Extensions screen on top`() {
        move { openExtensionsPage(null, null) }
        val opened = top().id
        move { openSharedRepoPage("https://repo.example") }
        assertStack(AppScreen.Home, AppScreen.Extensions(ExtensionsSubpage.REPOS, addRepo = "https://repo.example"))
        assertNotEquals(opened, top().id)
    }

    @Test fun `the same shared series link changes nothing until its highlight is used`() {
        move { openSharedSeriesPage(id, chapterTwo, "https://web.example") }
        val opened = top()
        move { openSharedSeriesPage(id, chapterTwo, "https://web.example") }
        assertSame(opened, top())
        move {
            opened.marks = opened.marks.copy(sharedFocusUsed = true)
            openSharedSeriesPage(id, chapterTwo, "https://web.example")
        }
        assertStack(AppScreen.Home, AppScreen.Series(id, shared = chapterTwo, link = SeriesPageLink("https://web.example")))
        assertNotEquals(opened.id, top().id)
    }

    @Test fun `another chapter's link replaces the page, and another series stacks on it`() {
        move { openSharedSeriesPage(id, chapterTwo, null) }
        move { openSharedSeriesPage(id, SharedEntryFocus(entryNumber = 3f), null) }
        val chapterThree = AppScreen.Series(id, shared = SharedEntryFocus(entryNumber = 3f), link = SeriesPageLink())
        assertStack(AppScreen.Home, chapterThree)
        move { openSharedSeriesPage(moved, null, null) }
        assertStack(AppScreen.Home, chapterThree, AppScreen.Series(moved, link = SeriesPageLink()))
    }

    @Test fun `a moved series takes its page's place only while that page is on top`() {
        move { push(AppScreen.Series(id)) }
        val page = top()
        go(AppScreen.Viewer)
        move { replaceSeriesPage(page, moved, null) }
        assertStack(AppScreen.Home, AppScreen.Series(id), AppScreen.Viewer)
        move { pop() }
        move { replaceSeriesPage(page, moved, null) }
        assertStack(AppScreen.Home, AppScreen.Series(moved))
    }

    @Test fun `going to a tab from any depth returns to the same Home`() {
        val home = top().id
        go(AppScreen.Settings(), AppScreen.Viewer)
        move { popToHome() }
        assertStack(AppScreen.Home)
        assertEquals(home, top().id)
    }

    @Test fun `a tab tapped while a screen slides over Home returns to Home on that tab`() {
        lateinit var pager: PagerState
        lateinit var scope: CoroutineScope
        compose.setContent {
            pager = rememberPagerState { TopLevelDestination.entries.size }
            scope = rememberCoroutineScope()
            TestScreenHost(navigation) { if (it.screen == AppScreen.Home) HorizontalPager(pager) { Box(Modifier.fillMaxSize()) } }
        }
        compose.runOnIdle {
            navigation.push(AppScreen.Settings())
            scope.launch { navigateTopLevelDestination(navigation, pager, TopLevelDestination.Library) }
        }
        compose.waitForIdle()
        assertStack(AppScreen.Home)
        assertEquals(TopLevelDestination.Library.ordinal, pager.currentPage)
    }

    private class VisitData : ViewModel() {
        var closed = false

        override fun onCleared() {
            closed = true
        }
    }

    private fun top() = navigation.current

    private fun go(vararg screens: AppScreen) = screens.forEach(navigation::push)

    private fun move(action: AppBackStack.() -> Unit) = navigation.action()

    private fun assertStack(vararg screens: AppScreen) = assertEquals(screens.toList(), navigation.entries.map { it.screen })
}
