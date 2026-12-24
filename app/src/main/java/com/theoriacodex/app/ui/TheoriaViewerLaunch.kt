package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.codex.CODEX_READ_FAILED
import com.theoriacodex.app.related.relatedViewerContext
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.source.mediaLookupSources
import com.theoriacodex.app.viewer.ViewerLaunchTarget
import com.theoriacodex.app.viewer.ViewerRelatedBinding
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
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
    search: SearchScope = currentSearch,
    canNavigate: () -> Boolean = { true },
): Boolean {
    if (!session.startsChannel) channelStart.cancel()
    features.offlineMedia.store.load()
    if (currentSearch !== search || !canNavigate()) return false
    if (saveContext && search.id == null) data.uiRestoreRepository.setViewerLaunchContext(session.context)
    if (currentSearch !== search || !canNavigate()) return false
    viewerSessions.retain(session.copy(mediaLookup = sources.registry.mediaLookupSources()))
    viewerReturn.launching(session.posts.map { it.id }, backStack.viewerLaunchTarget(singleTop))
    backStack.push(AppScreen.Viewer, reuseTop = singleTop)
    return true
}

internal fun AppBackStack.viewerLaunchTarget(singleTop: Boolean): ViewerLaunchTarget {
    val viewer = current.takeIf { it.screen == AppScreen.Viewer }
    return when {
        viewer == null -> ViewerLaunchTarget.NewRoot
        !singleTop || viewer.viewersBelow.isNotEmpty() -> ViewerLaunchTarget.OverRoot
        else -> ViewerLaunchTarget.ReusedRoot(viewer.id)
    }
}

internal suspend fun TheoriaShell.openFeedViewer(
    source: ViewerStreamSource,
    launch: FeedViewerLaunch,
    saveContext: Boolean,
    singleTop: Boolean,
    saveQuery: Query? = null,
    channel: ViewerChannelStart? = null,
    search: SearchScope = currentSearch,
) {
    if (channel == null) channelStart.cancel()
    val likeAction = feedLikeAction(source, search)
    val relatedBinding = ViewerRelatedBinding(source, routes.feed(source, search)?.viewerFeed?.queryHash.orEmpty())
    val session = viewerRouteWorkflow.prepareResumableSession(
        ViewerSession(
            posts = launch.posts,
            context = launch.context,
            liveSearchBinding = launch.liveSearchBinding,
            searchVisibilityFilters = launch.visibilityFilters,
            onToggleLike = likeAction,
            saveQuery = saveQuery,
            relatedBinding = relatedBinding,
            startsChannel = channel != null,
        ),
    )
    launchViewer(session.channelStart(channel), saveContext, singleTop, search, channel?.owns ?: { true })
}

internal class ViewerChannelStart(val owns: () -> Boolean)

internal fun TheoriaShell.channelOrigin(): () -> Boolean {
    val entry = backStack.current
    val tab = navigation.homeTabRoute
    return { backStack.current === entry && navigation.homeTabRoute == tab }
}

internal fun TheoriaShell.channelOriginOn(tab: TopLevelDestination): (() -> Boolean)? =
    channelOrigin().takeIf { backStack.current.screen == AppScreen.Home && navigation.homeTabRoute == tab.route }

private fun ViewerSession.channelStart(channel: ViewerChannelStart?) =
    if (channel == null) this else copy(initialMediaIndices = emptyMap())

internal fun TheoriaShell.openCodexViewer(
    codexId: String,
    visiblePosts: List<Post>,
    index: Int,
    filters: SearchVisibilityFilters,
    foldedCopies: Map<PostId, Set<PostId>> = emptyMap(),
) {
    val context = ViewerLaunchContext("codex:$codexId", index, ViewerStreamSource.CODEX, 0)
    openStaticViewer(visiblePosts, context, saveContext = true, filters, foldedCopies)
}

internal class CodexChannel(
    private val job: SoleJob,
    private val members: suspend (String) -> List<Post>,
    private val play: suspend (List<Post>, ViewerLaunchContext) -> Unit,
    private val toast: (String) -> Unit,
) {
    fun play(codexId: String, displayed: List<Post>?) = job.launchReplacing {
        val posts = displayed ?: runCatchingPreservingCancellation { members(codexId) }.getOrElse { return@launchReplacing toast(CODEX_READ_FAILED) }
        if (posts.isNotEmpty()) play(posts, ViewerLaunchContext("codex:$codexId", 0, ViewerStreamSource.CODEX, 0))
    }
}

internal fun TheoriaShell.playCodex(codexId: String, displayed: List<Post>?) {
    val owns = channelOrigin()
    CodexChannel(channelStart, ::savedOrder, { posts, context -> playChannel(posts, context, owns) }, ::toast).play(codexId, displayed)
}

private suspend fun TheoriaShell.savedOrder(codexId: String): List<Post> {
    val statisticsProfileId = ProfileLibraryIds.statisticsOwner(codexId, owners.settings.state.value.activeProfile.profileId)
    return codexMembers().sortedPosts(
        codexId, savedCodexSort(codexId), statisticsProfileId, data.statisticsRepository, features.mediaDurationCoordinator,
    )
}

internal suspend fun TheoriaShell.playChannel(posts: List<Post>, context: ViewerLaunchContext, owns: () -> Boolean) {
    val prepared = viewerRouteWorkflow.prepareResumableSession(ViewerSession(posts = posts, context = context, startsChannel = true))
    launchViewer(prepared.channelStart(ViewerChannelStart(owns)), saveContext = false, singleTop = false, canNavigate = owns)
}

internal fun TheoriaShell.openLibraryViewer(profileId: String, visiblePosts: List<Post>, index: Int, filters: SearchVisibilityFilters) {
    openStaticViewer(visiblePosts, ViewerLaunchContext(libraryViewerId(profileId), index, ViewerStreamSource.CODEX, 0), saveContext = true, filters)
}

internal fun TheoriaShell.openRelatedViewer(seed: Post, shelfPosts: List<Post>, index: Int) {
    openStaticViewer(shelfPosts, relatedViewerContext(seed, index), saveContext = false, SearchVisibilityFilters())
}

private fun TheoriaShell.openStaticViewer(
    visiblePosts: List<Post>,
    context: ViewerLaunchContext,
    saveContext: Boolean,
    filters: SearchVisibilityFilters,
    foldedCopies: Map<PostId, Set<PostId>> = emptyMap(),
) {
    channelStart.cancel()
    scope.launch {
        val session = viewerRouteWorkflow.prepareResumableSession(
            ViewerSession(visiblePosts, context, liveSearchBinding = false, searchVisibilityFilters = filters, foldedCopies = foldedCopies),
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
    channelStart.cancel()
    scope.launch {
        val session = viewerRouteWorkflow.prepareResumableSession(
            ViewerSession(posts = posts, context = context),
            startOver = startOver,
        )
        launchViewer(session, saveContext = true, singleTop = false)
    }
}

internal suspend fun TheoriaShell.openSinglePostViewer(
    queryHash: String,
    initialMediaIndex: Int = 0,
    canNavigate: () -> Boolean = { true },
    load: suspend () -> Post?,
) {
    val post = runCatchingPreservingCancellation { load() }.getOrNull()
    if (!canNavigate()) return
    if (post == null) {
        snackbarHostState.showSnackbar("This post could not be opened. Try again.")
        return
    }
    openViewerSession(queryHash, listOf(post), initialMediaIndex, canNavigate = canNavigate)
}

internal suspend fun TheoriaShell.openViewerSession(
    queryHash: String,
    posts: List<Post>,
    initialMediaIndex: Int = 0,
    startIndex: Int = 0,
    canNavigate: () -> Boolean = { true },
) {
    data.fileMirrors.learn(posts)
    if (!canNavigate()) return
    if (backStack.current.screen == AppScreen.Viewer) {
        routes.viewer.current?.clearSession(retainPresentation = true)
        viewerSessions.clear()
        backStack.closeViewers()
    }
    val selected = startIndex.coerceIn(0, posts.lastIndex.coerceAtLeast(0))
    val session = ViewerSession(
        posts = posts,
        context = ViewerLaunchContext(queryHash, selected, ViewerStreamSource.RECENTS, 0),
        liveSearchBinding = false,
        initialMediaIndices = posts.getOrNull(selected)?.let { current -> mapOf(current.id to initialMediaIndex) }.orEmpty(),
    )
    launchViewer(session, saveContext = true, singleTop = false, canNavigate = canNavigate)
}
