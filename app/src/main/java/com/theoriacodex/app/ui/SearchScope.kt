package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.theoriacodex.app.search.SearchViewModel
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.tags.PostTagSearchActions
import com.theoriacodex.app.ui.routes.PendingRouteActions
import com.theoriacodex.app.ui.routes.RouteOwnerSlot

private const val SEARCH_ORIGIN = "search-origin"

internal val NavBackStackEntry.searchOrigin: String?
    get() = if (destination.route == AppRoute.BranchSearch) id else savedStateHandle[SEARCH_ORIGIN]

@Composable
internal fun SearchOriginEffect(navController: NavController) {
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
            if (destination.route == AppRoute.Home || destination.route == AppRoute.BranchSearch) return@OnDestinationChangedListener
            val origin = controller.previousBackStackEntry?.searchOrigin ?: return@OnDestinationChangedListener
            controller.currentBackStackEntry?.savedStateHandle?.set(SEARCH_ORIGIN, origin)
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
}

@Stable
internal class SearchScope(val id: String? = null) {
    private val search = RouteOwnerSlot<SearchViewModel>()
    private val pending = PendingRouteActions<SearchAction>()
    val current get() = search.current
    var awaitsOwner by mutableStateOf(false)
        private set

    fun publish(owner: SearchViewModel) {
        search.publish(owner)
        awaitsOwner = false
        pending.flush { action -> owner.onAction(action); true }
    }

    fun dispatchOrQueue(action: SearchAction): Boolean =
        pending.dispatchOrEnqueue(action) { queued -> current?.onAction(queued) != null }

    private fun edit(action: SearchAction): Boolean {
        if (current == null) awaitsOwner = true
        return dispatchOrQueue(action)
    }

    val postTagSearchActions = PostTagSearchActions(
        addInclude = { post, term -> edit(SearchAction.AddPostIncludeTerm(post, term)) },
        addExclude = { post, term -> edit(SearchAction.AddPostExcludeTerm(post, term)) },
        removeInclude = { _, term -> edit(SearchAction.RemoveIncludeTerm(term)) },
        removeExclude = { _, term -> edit(SearchAction.RemoveExcludeTerm(term)) },
        addAlternative = { post, groupIndex, term ->
            edit(SearchAction.AddPostIncludeAlternative(post, groupIndex, term))
        },
        applyDraft = { dispatchOrQueue(SearchAction.ApplyDraft) },
    )
}
