package com.theoriacodex.app.ui.host

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.theoriacodex.app.ui.AppRoute
import com.theoriacodex.app.ui.TheoriaScreenHost
import com.theoriacodex.app.ui.opaqueScreen
import com.theoriacodex.app.viewer.ViewerCoveredLifecycle

internal enum class Kind(val route: String) {
    HOME(AppRoute.Home), SETTINGS(AppRoute.Settings), SEARCH(AppRoute.BranchSearch), CREATOR(AppRoute.CreatorProfile),
    VIEWER(AppRoute.Viewer), CODEX(AppRoute.CodexDetail),
}

internal class Shown(val kind: Kind, val id: String, val entry: Any, val visibility: AnimatedVisibilityScope)

internal class NavigationTestHost {
    private lateinit var navigation: NavHostController
    val currentId get() = navigation.currentBackStackEntry!!.id
    val currentKind get() = Kind.entries.first { it.route == navigation.currentDestination!!.route }
    val depth get() = navigation.currentBackStack.value.size - 1

    fun open(kind: Kind, singleTop: Boolean = false) =
        navigation.navigate(if (kind == Kind.CODEX) AppRoute.codexDetail("codex") else kind.route) { launchSingleTop = singleTop }

    fun back() {
        navigation.popBackStack()
    }

    @Composable
    fun Show(content: @Composable (Shown) -> Unit) {
        navigation = rememberNavController()
        TheoriaScreenHost(navigation, AppRoute.Home) {
            listOf(Kind.HOME, Kind.SETTINGS, Kind.SEARCH, Kind.CREATOR).forEach { kind ->
                opaqueScreen(kind.route) { content(Shown(kind, it.id, it, this)) }
            }
            composable(AppRoute.CodexDetail) { content(Shown(Kind.CODEX, it.id, it, this)) }
            composable(AppRoute.Viewer) { entry ->
                val top by navigation.currentBackStackEntryAsState()
                val covered = top.let { it != null && it.id != entry.id && it.destination.route in setOf(AppRoute.Viewer, AppRoute.BranchSearch) }
                ViewerCoveredLifecycle(covered) { content(Shown(Kind.VIEWER, entry.id, entry, this)) }
            }
        }
    }
}
