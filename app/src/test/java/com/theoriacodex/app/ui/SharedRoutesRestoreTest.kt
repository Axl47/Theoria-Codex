package com.theoriacodex.app.ui

import android.app.Application
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavGraph
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.series.ExtensionsSubpage
import com.theoriacodex.app.series.SeriesPageLink
import com.theoriacodex.app.series.SharedEntryFocus
import com.theoriacodex.app.series.extensionsArguments
import com.theoriacodex.app.series.seriesArguments
import com.theoriacodex.app.series.sharedExtensionsArguments
import com.theoriacodex.app.series.sharedSeriesArguments
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SharedRoutesRestoreTest {
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/manga/1")

    @Test
    fun `a back stack saved before shared links restores, and links open on their own routes (ADR 0240)`() {
        val before = controller {
            createGraph(startDestination = HOME) {
                composable(HOME) {}
                composable(LEGACY_SERIES, listOf(required("source"), required("address"), optional("entry"))) {}
                composable(LEGACY_EXTENSIONS, listOf(optional("page"))) {}
            }
        }
        before.navigate("series?source=${id.source.id}&address=%2Fmanga%2F1")
        before.navigate("extensions?page=REPOS")
        val saved = before.saveState()

        val after = controller().apply { restoreState(saved) }
        after.graph = after.currentGraph()

        assertEquals(listOf(HOME, AppRoute.Series, AppRoute.Extensions), after.currentBackStack.value.mapNotNull { it.destination.route })
        assertEquals("/manga/1", after.previousBackStackEntry?.arguments?.getString("address"))
        assertEquals("REPOS", after.currentBackStackEntry?.arguments?.getString("page"))

        after.navigate(AppRoute.series(id, shared = SharedEntryFocus(entryNumber = 2f), link = SeriesPageLink()))
        assertEquals(AppRoute.SharedSeries, after.currentDestination?.route)
        after.navigate(AppRoute.extensions(ExtensionsSubpage.REPOS, addRepo = "https://repo.example"))
        assertEquals(AppRoute.SharedExtensions, after.currentDestination?.route)
        after.navigate(AppRoute.series(id))
        assertEquals(AppRoute.Series, after.currentDestination?.route)
    }

    private fun controller(graph: (NavHostController.() -> NavGraph)? = null): NavHostController =
        NavHostController(ApplicationProvider.getApplicationContext()).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
            graph?.let { setGraph(it(), null) }
        }

    private fun NavHostController.currentGraph(): NavGraph = createGraph(startDestination = HOME) {
        composable(HOME) {}
        composable(AppRoute.Series, seriesArguments) {}
        composable(AppRoute.SharedSeries, sharedSeriesArguments) {}
        composable(AppRoute.Extensions, extensionsArguments) {}
        composable(AppRoute.SharedExtensions, sharedExtensionsArguments) {}
    }

    private fun required(name: String): NamedNavArgument = navArgument(name) { type = NavType.StringType }

    private fun optional(name: String): NamedNavArgument = navArgument(name) {
        type = NavType.StringType
        nullable = true
        defaultValue = null
    }

    private companion object {
        const val HOME = "home"
        const val LEGACY_SERIES = "series?source={source}&address={address}&entry={entry}"
        const val LEGACY_EXTENSIONS = "extensions?page={page}"
    }
}
