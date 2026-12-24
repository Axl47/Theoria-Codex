package com.theoriacodex.app.ui.host

import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import com.theoriacodex.app.ui.TheoriaScreenHost
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.rememberAppBackStack
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey

internal enum class Kind(val screen: AppScreen) {
    HOME(AppScreen.Home), SETTINGS(AppScreen.Settings()), SEARCH(AppScreen.BranchSearch()), CREATOR(AppScreen.Creator(CreatorProfile(SourceKey.PIXIV, "artist", "1"))),
    VIEWER(AppScreen.Viewer), CODEX(AppScreen.CodexDetail("codex")),
}

internal class Shown(val kind: Kind, val id: String)

internal class NavigationTestHost {
    private lateinit var stack: AppBackStack
    val currentId get() = stack.current.id
    val currentKind get() = kindOf(stack.current.screen)
    val depth get() = stack.entries.size

    fun open(kind: Kind, singleTop: Boolean = false) = stack.push(kind.screen, reuseTop = singleTop)

    fun back() {
        stack.pop()
    }

    @Composable
    fun Show(shared: SharedTransitionScope, content: @Composable (Shown) -> Unit) {
        stack = rememberAppBackStack()
        TheoriaScreenHost(stack, shared) { entry -> content(Shown(kindOf(entry.screen), entry.id)) }
    }

    private fun kindOf(screen: AppScreen) = Kind.entries.first { it.screen == screen }
}
