package com.theoriacodex.app.ui

import androidx.navigation.NavController
import com.theoriacodex.app.related.relatedViewerContext
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.viewer.ViewerLaunchTarget
import com.theoriacodex.app.viewer.ViewerRelatedBinding
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import kotlinx.coroutines.launch

internal data class FeedViewerLaunch(
    val posts: List<Post>,
    val context: ViewerLaunchContext,
    val liveSearchBinding: Boolean,
    val visibilityFilters: SearchVisibilityFilters,
)

internal suspend fun TheoriaShell.launchViewer(
    session: ViewerSession,
    saveContext: Boolean,
    singleTop: Boolean,
    canNavigate: () -> Boolean = { true },
): Boolean {
    features.offlineMedia.store.load()
    if (saveContext) data.uiRestoreRepository.setViewerLaunchContext(session.context)
    if (!canNavigate()) return false
    viewerSessions.retain(session)
    viewerReturn.launching(session.posts.map { it.id }, navController.viewerLaunchTarget(singleTop))
    navController.navigate(AppRoute.Viewer) { launchSingleTop = singleTop }
    return true
}

internal fun NavController.viewerLaunchTarget(singleTop: Boolean): ViewerLaunchTarget {
    val viewer = currentBackStackEntry?.takeIf { it.destination.route == AppRoute.Viewer }
    return when {
        viewer == null -> ViewerLaunchTarget.NewRoot
        !singleTop || previousBackStackEntry?.destination?.route == AppRoute.Viewer -> ViewerLaunchTarget.OverRoot
        else -> ViewerLaunchTarget.ReusedRoot(viewer.id)
    }
}

internal suspend fun TheoriaShell.openFeedViewer(
    source: ViewerStreamSource,
    launch: FeedViewerLaunch,
    saveContext: Boolean,
    singleTop: Boolean,
    saveQuery: Query? = null,
) {
    val likeAction = feedLikeAction(source)
    val relatedBinding = ViewerRelatedBinding(source, routes.feed(source)?.viewerFeed?.queryHash.orEmpty())
    val session = viewerRouteWorkflow.prepareResumableSession(
        ViewerSession(
            posts = launch.posts,
            context = launch.context,
            liveSearchBinding = launch.liveSearchBinding,
            searchVisibilityFilters = launch.visibilityFilters,
            onToggleLike = likeAction,
            saveQuery = saveQuery,
            relatedBinding = relatedBinding,
        ),
    )
    launchViewer(session, saveContext, singleTop)
}

internal fun TheoriaShell.openCodexViewer(
    codexId: String,
    visiblePosts: List<Post>,
    index: Int,
    filters: SearchVisibilityFilters = SearchVisibilityFilters(),
) {
    openStaticViewer(visiblePosts, ViewerLaunchContext("codex:$codexId", index, ViewerStreamSource.CODEX, 0), saveContext = true, filters)
}

internal fun TheoriaShell.openLibraryViewer(profileId: String, visiblePosts: List<Post>, index: Int, filters: SearchVisibilityFilters) {
    openStaticViewer(visiblePosts, ViewerLaunchContext(libraryViewerId(profileId), index, ViewerStreamSource.CODEX, 0), saveContext = true, filters)
}

internal fun TheoriaShell.openRelatedViewer(seed: Post, shelfPosts: List<Post>, index: Int) {
    openStaticViewer(shelfPosts, relatedViewerContext(seed, index), saveContext = false)
}

private fun TheoriaShell.openStaticViewer(
    visiblePosts: List<Post>,
    context: ViewerLaunchContext,
    saveContext: Boolean,
    filters: SearchVisibilityFilters = SearchVisibilityFilters(),
) {
    scope.launch {
        val session = viewerRouteWorkflow.prepareResumableSession(
            ViewerSession(posts = visiblePosts, context = context, liveSearchBinding = false, searchVisibilityFilters = filters),
        )
        launchViewer(session, saveContext, singleTop = false)
    }
}

internal fun TheoriaShell.openRecentSection(
    entries: List<RecentPostEntry>,
    index: Int,
    section: RecentPostSection,
    startOver: Boolean = false,
) {
    val posts = entries.map { entry -> entry.post }
    if (posts.isEmpty()) return
    val context = ViewerLaunchContext(
        queryHash = "recents:${section.name.lowercase()}",
        startIndex = index.coerceIn(0, posts.lastIndex),
        streamSource = ViewerStreamSource.RECENTS,
        scrollOffsetHint = 0,
        recentsSection = section,
    )
    scope.launch {
        val session = viewerRouteWorkflow.prepareResumableSession(
            ViewerSession(posts = posts, context = context),
            startOver = startOver,
        )
        launchViewer(session, saveContext = true, singleTop = false)
    }
}

internal suspend fun TheoriaShell.openSinglePostViewer(queryHash: String, initialMediaIndex: Int = 0, load: suspend () -> Post?) {
    val post = runCatchingPreservingCancellation { load() }.getOrNull()
    if (post == null) {
        snackbarHostState.showSnackbar("This post could not be opened. Try again.")
        return
    }
    openViewerSession(queryHash, listOf(post), initialMediaIndex)
}

internal suspend fun TheoriaShell.openViewerSession(
    queryHash: String,
    posts: List<Post>,
    initialMediaIndex: Int = 0,
    startIndex: Int = 0,
) {
    data.fileMirrors.learn(posts)
    if (navigation.currentRoute == AppRoute.Viewer) {
        routes.viewer.current?.clearSession(retainPresentation = true)
        viewerSessions.clear()
        do {
            val popped = navController.popBackStack()
        } while (popped && navController.currentDestination?.route == AppRoute.Viewer)
    }
    val selected = startIndex.coerceIn(0, posts.lastIndex.coerceAtLeast(0))
    val session = ViewerSession(
        posts = posts,
        context = ViewerLaunchContext(queryHash, selected, ViewerStreamSource.RECENTS, 0),
        liveSearchBinding = false,
        initialMediaIndices = posts.getOrNull(selected)?.let { current -> mapOf(current.id to initialMediaIndex) }.orEmpty(),
    )
    launchViewer(session, saveContext = true, singleTop = false)
}
