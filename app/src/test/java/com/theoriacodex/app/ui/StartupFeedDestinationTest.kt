package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.theoriacodex.app.di.StartupFeedPrefetch
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StartupFeedDestinationTest {
    @get:Rule val compose = createComposeRule()
    private val startup = StartupFeedPrefetch()
    private val search = MutableStateFlow(SearchUiState(restoration = SearchRestorationUiState.Restoring))
    private var route by mutableStateOf(AppRoute.Home)
    private var tab by mutableStateOf(TopLevelDestination.Search.route)
    private var stopped = false

    private fun launch() {
        startup.hostCreated()
        startup.schedule(CoroutineScope(Dispatchers.Unconfined)) { { stopped = true } }
        compose.setContent { StartupFeedDestinationEffect(startup, route, tab, search) }
    }

    @Test fun `opening directly into the Viewer retires downloads for a Search that never appeared`() {
        route = AppRoute.Viewer
        launch()
        compose.runOnIdle { assertTrue(stopped) }
    }

    @Test fun `opening the Viewer preserves the pending card transfer but leaving for Library retires it (ADR 0269)`() {
        launch()
        compose.runOnIdle { route = AppRoute.Viewer }
        compose.runOnIdle {
            assertFalse(stopped)
            tab = TopLevelDestination.Library.route
            route = AppRoute.Home
        }
        compose.runOnIdle { assertTrue(stopped) }
    }

    @Test fun `a failed Search restore retires startup downloads even though the tab is still selected (ADR 0269)`() {
        launch()
        compose.runOnIdle {
            assertFalse(stopped)
            search.value = SearchUiState(restoration = SearchRestorationUiState.Failed("Failed"))
        }
        compose.runOnIdle { assertTrue(stopped) }
    }
}
