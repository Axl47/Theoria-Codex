package com.theoriacodex.app.ui

import com.theoriacodex.app.series.ExtensionsDestination
import com.theoriacodex.app.series.extensionsArguments
import com.theoriacodex.app.series.seriesArguments
import com.theoriacodex.app.series.seriesSourceResultsArguments
import com.theoriacodex.app.series.sharedExtensionsArguments
import com.theoriacodex.app.series.sharedSeriesArguments
import com.theoriacodex.app.series.SeriesSourceResultsDestination
import com.theoriacodex.app.series.SeriesPageDestination
import com.theoriacodex.app.series.shareSeriesEntry
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.emptyFlow
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.components.ProvidePostActions
import com.theoriacodex.app.ui.components.feedDurations
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import com.theoriacodex.app.ui.routes.BrowsingDestinationState
import com.theoriacodex.app.ui.routes.ViewerRouteWorkflow
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.theoriacodex.app.BuildConfig
import com.theoriacodex.app.codex.CodexDetailScreen
import com.theoriacodex.app.codex.CodexLoadState
import com.theoriacodex.app.codex.CodexHeaderActions
import com.theoriacodex.app.codex.CodexUndoAnchors
import com.theoriacodex.app.codex.SAVED_CODEX_ID
import com.theoriacodex.app.media.CodexOfflineRemovalUndo
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.media.MediaDurationRouteViewModel
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.RelatedShelfBinding
import com.theoriacodex.app.related.requestOrNull
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.tags.LocalPostTagSearchActions
import com.theoriacodex.app.tags.PostTagSearchActions
import com.theoriacodex.app.ui.components.codexFeedFabContext
import com.theoriacodex.app.ui.components.creatorFeedFabContext
import com.theoriacodex.app.ui.routes.BrowsingDestinationStateBoundary
import com.theoriacodex.app.ui.routes.CodexDetailDestinationState
import com.theoriacodex.app.ui.routes.CodexDetailDestinationStateBoundary
import com.theoriacodex.app.ui.routes.CreatorProfileStateSaver
import com.theoriacodex.app.ui.routes.CreatorRoute
import com.theoriacodex.app.ui.routes.CreatorRouteCallbacks
import com.theoriacodex.app.ui.routes.CreatorRouteConfig
import com.theoriacodex.app.ui.routes.SavedBackHeader
import com.theoriacodex.app.ui.routes.SavedCodexRoute
import com.theoriacodex.app.ui.routes.ViewerDestinationState
import com.theoriacodex.app.ui.routes.ViewerDestinationStateBoundary
import com.theoriacodex.app.ui.routes.ViewerRoute
import com.theoriacodex.app.ui.routes.ViewerRouteDependencies
import com.theoriacodex.app.ui.routes.ViewerRouteEffectCallbacks
import com.theoriacodex.app.ui.routes.ViewerRouteLiveSourceState
import com.theoriacodex.app.ui.routes.virtualCodexUi
import com.theoriacodex.app.ui.trails.forLevel
import com.theoriacodex.app.ui.trails.isTrailLevel
import com.theoriacodex.app.ui.trails.rememberViewerLevel
import com.theoriacodex.app.viewer.LocalViewerEntryId
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.ViewerCoveredLifecycle
import com.theoriacodex.app.viewer.ViewerReturnLifetime
import com.theoriacodex.app.viewer.ViewerReturnOriginLifetime
import com.theoriacodex.app.viewer.ViewerViewModel
import com.theoriacodex.app.viewer.ViewerScreenCallbacks
import com.theoriacodex.app.viewer.ViewerScreenConfig
import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.viewerMediaPrefetcher
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.CodexUsageTarget
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.SettingChoices
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.checks.creatorUnitId
import com.theoriacodex.data.repository.membersOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun NavGraphBuilder.theoriaDestinations(
    shell: TheoriaShell,
    sharedScope: SharedTransitionScope,
    homeChrome: @Composable (@Composable (Modifier) -> Unit) -> Unit,
) {
    opaqueScreen(AppRoute.Home, reachesBottomEdge = true) {
        val codexMorph = remember { CodexMorphScope(sharedScope, this) }
        homeChrome { modifier ->
            Box(modifier) {
                CompositionLocalProvider(LocalCodexMorph provides codexMorph) { HomePager(shell) }
            }
        }
    }
    composable(
        route = AppRoute.CodexDetail,
        arguments = listOf(navArgument("codexId") { type = NavType.StringType }),
    ) { entry ->
        CodexDetailEntry(shell, entry, sharedScope, this)
    }
    opaqueScreen(AppRoute.LibrarySearch, listOf(navArgument("profileId") { type = NavType.StringType })) { entry ->
        LibrarySearchDestination(shell, entry)
    }
    opaqueScreen(AppRoute.BranchSearch) { entry ->
        val initial = remember(entry) { entry.branchSearchAction() }
        SearchDestination(shell, shell.routes.searchFor(entry), initial)
    }
    opaqueScreen(AppRoute.CreatorProfile) { entry -> CreatorDestination(shell, shell.routes.searchFor(entry)) }
    composable(AppRoute.Viewer) { entry ->
        val top by shell.navController.currentBackStackEntryAsState()
        CompositionLocalProvider(LocalViewerEntryId provides entry.id) {
            ViewerReturnLifetime(this) { shell.navController.currentDestination?.route != AppRoute.Viewer && !entry.isTrailLevel() }
            ViewerCoveredLifecycle(covered = top.let { it != null && it.id != entry.id && (it.destination.route == AppRoute.Viewer || it.destination.route == AppRoute.BranchSearch) }) {
                Box(Modifier.padding(screenBottomInsets.asPaddingValues()), propagateMinConstraints = true) { ViewerDestination(shell, entry) }
            }
        }
    }
    opaqueScreen(AppRoute.Settings) { SettingsScreenDestination(shell) }
    opaqueScreen(AppRoute.Series, seriesArguments) { entry -> SeriesPageDestination(shell, entry) }
    opaqueScreen(AppRoute.SeriesSourceResults, seriesSourceResultsArguments) { entry -> SeriesSourceResultsDestination(shell, entry) }
    opaqueScreen(AppRoute.SharedSeries, sharedSeriesArguments) { entry -> SeriesPageDestination(shell, entry) }
    opaqueScreen(AppRoute.Extensions, extensionsArguments) { entry -> ExtensionsDestination(shell, entry) }
    opaqueScreen(AppRoute.SharedExtensions, sharedExtensionsArguments) { entry -> ExtensionsDestination(shell, entry) }
    opaqueScreen(AppRoute.Triage, triageArguments) { entry -> TriageDestination(shell, entry.triageRequest(), shell.routes.searchFor(entry)) }
}

@Composable
private fun CodexDetailEntry(
    shell: TheoriaShell,
    entry: NavBackStackEntry,
    sharedScope: SharedTransitionScope,
    entryScope: AnimatedContentScope,
) {
    BackHandler { shell.navController.popBackStack() }
    val codexId = requireNotNull(entry.arguments?.getString("codexId"))
    val activeProfileId = shell.owners.settings.state.collectAsStateWithLifecycle().value.activeProfile.profileId
    val statisticsProfileId = ProfileLibraryIds.statisticsOwner(codexId, activeProfileId)
    RecordCodexEntryEffect(entry, statisticsProfileId, codexId, shell.data.statisticsRepository, shell.data.codexRepository)
    val codexMorph = remember { CodexMorphScope(sharedScope, entryScope) }
    Box(
        Modifier.fillMaxSize().codexMorph(codexId, codexMorph).background(MaterialTheme.colorScheme.background)
            .padding(screenBottomInsets.asPaddingValues()),
    ) {
        if (codexId == SAVED_CODEX_ID) {
            SavedCodexRoute(
                data = shell.data,
                sources = shell.sources,
                features = shell.features,
                restoreRegistry = shell.feedFabRestoreRegistry,
                header = { SavedBackHeader { shell.navController.popBackStack() } },
                onOpenCodex = { shell.navController.navigate(AppRoute.codexDetail(it)) },
                onOpenViewer = shell::openCodexViewer,
                onOpenCodexActions = shell.overlays::openCollectionActions,
                onMoreLike = shell::moreLikeCodex,
                resolvePost = { shell.viewerRouteWorkflow.resolvePost(it, ViewerStreamSource.CODEX) },
                onGoToSearch = { shell.showSearch() },
            )
            CodexOfflineRemovalUndo(Modifier.align(Alignment.BottomCenter))
        } else if (ProfileLibraryIds.isSmartCodex(codexId)) {
            SmartCodexDestination(shell, entry, codexId)
        } else {
            CodexDetailDestination(shell, codexId, entry.codexTagSheetRequest())
        }
    }
}

@Composable
private fun CodexDetailDestination(shell: TheoriaShell, codexId: String, tagSheet: CodexTagSheetRequest) {
    val fabContext = codexFeedFabContext(codexId)
    val fabRestoreState = shell.feedFabRestoreRegistry.state(fabContext) ?: return
    val sortMode = fabRestoreState.sortMode?.let { encoded ->
        CodexSortMode.entries.firstOrNull { mode -> mode.name == encoded }
    } ?: CodexSortMode.NEWEST_SAVED
    val durationOwner = viewModel<MediaDurationRouteViewModel>(
        key = "codex-detail-duration-$codexId",
        factory = MediaDurationRouteViewModel.factory(shell.features.mediaDurationCoordinator, "codex-detail:$codexId"),
    )
    val durationStates by durationOwner.states.collectAsStateWithLifecycle()
    CodexDetailDestinationStateBoundary(
        codexId = codexId,
        sortMode = sortMode,
        fabRestoreState = fabRestoreState,
        data = shell.data,
        sources = shell.sources,
        features = shell.features,
        durationStates = durationStates,
    ) { state ->
        SideEffect {
            durationOwner.synchronize(
                identity = codexId,
                posts = state.posts,
                resolveInBackground = state.resolveUnknownAnimatedDurations,
            )
        }
        CodexDetailContent(shell, codexId, sortMode, fabContext, fabRestoreState, state, durationOwner, durationStates, tagSheet)
    }
}

@Composable
private fun CodexDetailContent(
    shell: TheoriaShell,
    codexId: String,
    sortMode: CodexSortMode,
    fabContext: String,
    fabRestoreState: FeedFabRestoreState,
    state: CodexDetailDestinationState,
    durationOwner: MediaDurationRouteViewModel,
    durationStates: MediaDurationStates,
    tagSheet: CodexTagSheetRequest,
) {
    val routes = shell.routes
    val commands = shell.owners.codexCommands
    val virtualUi = virtualCodexUi(
        state, fabRestoreState, { shell.feedFabRestoreRegistry.update(fabContext, it) },
        { shell.navController.popBackStack() }, { shell.overlays.showFollowedCreators = true },
        { shell.overlays.showSavedSearchManagement = true }, shell.savedSearchActions, shell::moreLikeCodex,
    )
    val liveOwner = state.followedOwner ?: state.savedSearchOwner
    val activeProfileId = shell.owners.settings.state.collectAsStateWithLifecycle().value.activeProfile.profileId
    val newPosts = rememberCollectionNewPostsSeen(shell.data, codexId, state.copies)
    ProvidePostActions(toggleLike = liveOwner?.let { shell.relatedLikeAction(it.related) }) {
        CodexDetailScreen(
            codexId = codexId,
            codexName = state.codex?.name,
            headerActions = CodexHeaderActions(
                onRename = { name -> commands.rename(codexId, name, CodexUndoAnchors.detail(codexId)) },
                onOpenActions = { displayed -> shell.overlays.openCodexActions(codexId, displayed) },
                onTopUpOffline = { shell.transfers.offline.makeAvailableOffline(codexId) },
            ),
            customHeader = virtualUi?.header,
            onNewPostsSeen = newPosts?.onSeen,
            covered = shell::coversCollection,
            unreadPostIds = remember(newPosts, state.posts) { newPosts?.among(state.posts).orEmpty() },
            copies = state.copies,
            newPostIds = state.newPostIds,
            related = liveOwner?.let { owner -> rememberRelatedShelfBinding(shell, owner.relatedState, owner.related) },
            customFilters = virtualUi?.filters,
            customFiltersActive = virtualUi?.filtersActive == true,
            emptyMessage = virtualUi?.emptyMessage,
            load = if (state.loading) CodexLoadState.Loading else CodexLoadState.Ready,
            posts = state.posts,
            sortMode = sortMode,
            availableSources = state.availableSources,
            pixivUgoiraClient = shell.sources.pixivUgoiraClient,
            durations = durationOwner.feedDurations(durationStates, state.resolveUnknownAnimatedDurations),
            resolvePostById = { postId -> shell.viewerRouteWorkflow.resolvePost(postId, ViewerStreamSource.CODEX) },
            onOpenViewer = { posts, index, filters -> shell.openCodexViewer(codexId, posts, index, filters, state.copies) },
            onRemovePosts = { posts -> commands.remove(codexId, state.items, posts) },
            onAddPostsToAnotherCodex = { posts -> shell.pendingSave.request(posts, excludedCodexId = codexId) },
            onSavePostToDevice = { post ->
                shell.transfers.downloads.submitPosts(listOf(post), originLabel = "Codex · ${state.codex?.name ?: "Collection"}")
                shell.transfers.showDownloads = true
            },
            onGoToSearch = { shell.showSearch() },
            onBack = { shell.navController.popBackStack() },
            fabRestoreState = fabRestoreState,
            onFabRestoreStateChange = { updated -> shell.feedFabRestoreRegistry.update(fabContext, updated) },
            onSearchSites = shell::searchFromCodex,
            tagSheetRequested = tagSheet.requested,
            onTagSheetRequestHandled = tagSheet.onHandled,
            liveOwner = liveOwner,
            predictedTags = shell.features.pictureTags.library,
            smartEntries = rememberSmartCodexEntries(
                shell, ProfileLibraryIds.statisticsOwner(codexId, activeProfileId), offerSave = false, fabRestoreState,
            ).takeIf { virtualUi == null },
        )
    }
}

@Composable
private fun CreatorDestination(shell: TheoriaShell, search: SearchScope) {
    val routes = shell.routes
    val entryCreator by rememberSaveable(stateSaver = CreatorProfileStateSaver) { mutableStateOf(shell.pendingCreatorProfile) }
    BrowsingDestinationStateBoundary(shell.data, shell.sources) { state ->
        val creator = entryCreator ?: return@BrowsingDestinationStateBoundary
        val members = state.settings.creatorAliases.membersOf(creator)
        val creatorIdentity = if (members.size > 1) creatorGroupKey(members) else creator.profileId ?: creator.uploadsQuery ?: creator.displayName
        val fabContext = creatorFeedFabContext(members.first().source.id, creatorIdentity)
        val fabRestoreState = shell.feedFabRestoreRegistry.state(fabContext) ?: return@BrowsingDestinationStateBoundary
        val follows = state.settings.followedCreators
        val followedMembers = remember(follows, members) {
            follows.map { it.creator }.filter { followed -> members.any { it.followKey() == followed.followKey() } }
        }
        val followed = followedMembers.size == members.size
        val unitId = remember(follows, state.settings.creatorAliases, members) { creatorUnitId(follows, state.settings.creatorAliases, members) }
        LaunchedEffect(unitId) { unitId?.let { shell.data.unitAlerts.engage(it) } }
        val newPosts = rememberNewPostsSeen(shell.data, remember(follows) { follows.map { it.creator } })
        ProvidePostActions(toggleLike = { post -> shell.feedLikeAction(ViewerStreamSource.CREATOR_PROFILE, search)(post) }) {
            CreatorRoute(
                coordinator = shell.features.creatorProfile,
                relatedPostsLoader = shell.features.relatedPosts,
                mediaDurationCoordinator = shell.features.mediaDurationCoordinator,
                pixivUgoiraClient = shell.sources.pixivUgoiraClient,
                config = CreatorRouteConfig(
                    marks = state.feedMarks(shell.pendingLikePostIds[state.activeProfile.profileId].orEmpty()),
                    followed = followed,
                    newPosts = newPosts,
                    activeCreator = creator,
                    activeMembers = members,
                    availableSources = state.availableSources,
                    resolveUnknownAnimatedDurations = state.settings.contentFilters.resolveUnknownAnimatedDurations,
                ),
                fabRestoreState = fabRestoreState,
                onFabRestoreStateChange = { updated -> shell.feedFabRestoreRegistry.update(fabContext, updated) },
                callbacks = CreatorRouteCallbacks(
                    onToggleFollow = shell.owners.follows::toggle,
                    onLink = shell.owners.follows::link,
                    onUnlink = shell.owners.follows::unlink,
                    linkCandidates = { shown -> rememberLinkCandidates(shell, state.settings, shown) },
                    onOpenViewer = { effect ->
                        shell.openFeedViewer(
                            ViewerStreamSource.CREATOR_PROFILE,
                            FeedViewerLaunch(effect.posts, effect.context, effect.liveSearchBinding, effect.visibilityFilters),
                            search = search,
                            saveContext = false,
                            singleTop = !effect.liveSearchBinding,
                        )
                    },
                    onNavigateBack = { shell.navController.popBackStack() },
                    onOpenUrl = { url -> openInBrowser(shell.appContext, url) },
                ),
                onOwnerAvailable = routes.creator::publish,
            )
        }
    }
}

@Composable
private fun ViewerDestination(shell: TheoriaShell, entry: NavBackStackEntry) {
    val routes = shell.routes
    val level = rememberViewerLevel(shell.navController, entry, shell.viewerSessions.session.value?.sessionId)
    if (!level.isFork) ViewerReturnOriginLifetime(entry.id)
    val search = remember(entry) { routes.searchFor(entry) }
    val workflow = remember(shell, search) { shell.viewerWorkflowFor(search) }
    val tagActions = remember(search) { viewerTagSearchActions(search) }
    val effectCallbacks = remember(shell, level.isFork, level.feed, workflow) {
        viewerEffectCallbacks(shell, tagActions, search, workflow).forLevel(level) { shell.navController.popBackStack() }
    }
    val screenCallbacks = remember(shell, workflow) { viewerScreenCallbacks(shell, search, workflow) }
    val onOwnerChanged = remember<(ViewerViewModel?) -> Unit>(routes.viewer) {
        var published: ViewerViewModel? = null
        { owner -> if (owner != null) routes.viewer.publish(owner.also { published = it }) else published?.let(routes.viewer::withdraw) }
    }
    DisposableEffect(shell) { onDispose { shell.flushPendingWrites() } }
    val forSeries = rememberSeriesViewerConfig(shell)
    val onCodexUsageTargetChanged = rememberViewerCodexUsageTargetHandler(shell, entry)
    ViewerDestinationStateBoundary(
        data = shell.data,
        sources = shell.sources,
        feedOwners = routes.feeds(search) + listOfNotNull(level.feed),
    ) { state ->
        CompositionLocalProvider(LocalPostTagSearchActions provides tagActions) {
            ViewerRoute(
                dependencies = ViewerRouteDependencies(
                    onCodexUsageTargetChanged = onCodexUsageTargetChanged,
                    sessionRetentionOwner = shell.viewerSessions,
                    canonicalizePost = shell.features.offlineMedia::withoutOfflineLocations,
                    postResolver = workflow,
                    mediaPrefetcher = viewerMediaPrefetcher(shell.appContext, shell.sources.pixivUgoiraClient) { state.browsing.settings.viewer.videoQuality },
                    mediaDurationCoordinator = shell.features.mediaDurationCoordinator,
                    commentsLoader = shell.features.comments,
                    viewerQueue = shell.features.viewerQueue,
                    restoreSession = workflow::restoreSession,
                ),
                config = forSeries(state.browsing.viewerScreenConfig(shell.sources.pixivUgoiraClient, LocalPostMenuActions.current.likedPostIds.value)),
                liveSourceState = viewerLiveSourceState(state, shell.pendingLikePostIds[state.browsing.activeProfile.profileId].orEmpty()),
                effectCallbacks = effectCallbacks,
                screenCallbacks = screenCallbacks,
                onOwnerChanged = onOwnerChanged,
                level = level,
                returnEntryId = entry.id,
            )
        }
    }
}

@Composable
private fun rememberViewerCodexUsageTargetHandler(
    shell: TheoriaShell,
    entry: NavBackStackEntry,
): (CodexUsageTarget?) -> Unit {
    val currentEntryId = shell.navController.currentBackStackEntryAsState().value?.id
    val isCurrent = currentEntryId == entry.id
    val latestTarget = remember { mutableStateOf<CodexUsageTarget?>(null) }
    val codexId = latestTarget.value?.codexId
    val codexName by produceState<String?>(null, codexId) {
        value = codexId?.let { id ->
            com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation {
                shell.data.codexRepository.observeCodex(id).first()?.name
            }.getOrNull()
        }
    }
    val publish: (CodexUsageTarget?) -> Unit = { target ->
        if (shell.navController.currentBackStackEntry?.id == entry.id) {
            val named = target?.let {
                if (it.codexName == null && it.codexId == codexId) it.copy(codexName = codexName) else it
            }
            shell.features.appUsageTracker.onCodexTargetChanged(named)
        }
    }
    LaunchedEffect(isCurrent, codexId, codexName) { if (isCurrent) latestTarget.value?.let(publish) }
    return { target ->
        latestTarget.value = target
        publish(target)
    }
}

@Composable
private fun rememberSeriesViewerConfig(shell: TheoriaShell): (ViewerScreenConfig) -> ViewerScreenConfig {
    val owner = shell.routes.viewer.current ?: return { it }
    val session = owner.session.collectAsStateWithLifecycle().value
        ?.takeIf { it.context.streamSource == ViewerStreamSource.SERIES }
        ?: return { it }
    LaunchedEffect(owner) {
        val reader = shell.seriesReader ?: return@LaunchedEffect
        if (owner.getCloseable<AutoCloseable>(SERIES_READER_KEY) == null) {
            reader.opened()
            owner.addCloseable(SERIES_READER_KEY, AutoCloseable(reader::closed))
        }
    }
    val reading = session.series as? ViewerSeries.Reading
    val mode by remember(session.context.queryHash, reading != null) {
        shell.seriesReader?.takeIf { reading != null }?.readingMode(session) ?: emptyFlow()
    }.collectAsStateWithLifecycle(initialValue = reading?.mode)
    val modes = mode?.let { chosen -> session.posts.associate { it.id to chosen } }.orEmpty()
    val layout by remember(session.context.queryHash, reading != null) {
        shell.seriesReader?.takeIf { reading != null }?.pageLayout(session) ?: emptyFlow()
    }.collectAsStateWithLifecycle(initialValue = reading?.pageLayout ?: PageLayout.SINGLE)
    val layouts = session.posts.associate { it.id to layout }
    val marks by remember(session.sessionId) { shell.seriesReader?.stripMarks(session) ?: emptyFlow() }
        .collectAsStateWithLifecycle(initialValue = session.stripMarks)
    return { it.copy(galleryReadingModes = modes, pageLayouts = layouts, stripMarks = marks) }
}

private const val SERIES_READER_KEY = "series-reader"

private fun BrowsingDestinationState.viewerScreenConfig(pixivUgoiraClient: PixivUgoiraClient, shownLikes: Set<PostId>) = ViewerScreenConfig(
    playbackMode = settings.viewer.playbackMode,
    videoQuality = settings.viewer.videoQuality,
    pixivUgoiraClient = pixivUgoiraClient,
    invertMultiImageScrollDirection = settings.viewer.invertMultiImageScrollDirection,
    instantSeek = settings.viewer.instantSeek,
    orientationLock = settings.viewer.orientationLock,
    commentOrder = settings.viewer.commentOrder,
    subtitleSizePercent = settings.viewer.subtitleSizePercent,
    likedPostIds = shownLikes,
    galleryReadingModes = galleryReadingModes,
    pageLayouts = galleryPageLayouts,
    creatorBrowsing = creatorBrowsing,
    playbackDiagnosticsEnabled = BuildConfig.BENCHMARK_FIXTURES_ENABLED,
)

private fun viewerLiveSourceState(
    state: ViewerDestinationState,
    pendingLikes: Set<PostId>,
) = ViewerRouteLiveSourceState(
    feeds = state.feeds.mapValues { (_, feed) -> feed.copy(retainedLikedPostIds = feed.retainedLikedPostIds + pendingLikes) },
    likedPostIds = state.browsing.likedPostIds,
    savedPostIds = state.browsing.savedPostIds,
    watchedPostIds = state.browsing.watchedPostIds,
)

private suspend fun TheoriaShell.viewerDownloadOrigin(): String {
    val launch = routes.viewer.current?.session?.value?.context
    return when (launch?.streamSource) {
        ViewerStreamSource.SEARCH, ViewerStreamSource.TRAIL -> "Search"
        ViewerStreamSource.FOR_YOU -> "For You"
        ViewerStreamSource.CODEX -> if (launch.queryHash.startsWith(LIBRARY_VIEWER_PREFIX)) "Library" else {
            val id = launch.queryHash.removePrefix("codex:")
            val name = data.codexRepository.observeCodices().first().firstOrNull { it.codexId == id }?.name
            "Codex · ${name ?: "Collection"}"
        }
        ViewerStreamSource.CREATOR_PROFILE -> "Creator profile"
        ViewerStreamSource.RECENTS -> "History"
        ViewerStreamSource.RELATED -> "Related posts"
        ViewerStreamSource.SERIES -> "Series"
        null -> "Viewer"
    }
}

private fun TheoriaShell.clearViewerContext(search: SearchScope) {
    if (search === routes.home) scope.launch { features.search.setViewerLaunchContext(null) }
}

private fun viewerTagSearchActions(search: SearchScope): PostTagSearchActions {
    fun stage(edit: SearchAction.DraftEdit) = search.dispatchOrQueue(SearchAction.StageDraftEdit(edit))
    return PostTagSearchActions(
        addInclude = { post, term -> stage(SearchAction.AddPostIncludeTerm(post, term)) },
        addExclude = { post, term -> stage(SearchAction.AddPostExcludeTerm(post, term)) },
        removeInclude = { _, term -> stage(SearchAction.RemoveIncludeTerm(term)) },
        removeExclude = { _, term -> stage(SearchAction.RemoveExcludeTerm(term)) },
        addAlternative = { post, groupIndex, term -> stage(SearchAction.AddPostIncludeAlternative(post, groupIndex, term)) },
        applyDraft = search.postTagSearchActions.applyDraft,
    )
}

private fun viewerEffectCallbacks(shell: TheoriaShell, tagActions: PostTagSearchActions, search: SearchScope, workflow: ViewerRouteWorkflow) = ViewerRouteEffectCallbacks(
    onSavePost = { post, context ->
        shell.requestSaveToCodex(
            post = post,
            fromForYou = context.streamSource == ViewerStreamSource.FOR_YOU,
            searchQuery = shell.routes.viewer.current?.session?.value
                ?.takeIf { it.context.queryHash == context.queryHash }?.saveQuery,
        )
    },
    onDownloadMedia = { request ->
        if (request == null) {
            shell.snackbarHostState.showSnackbar("Media is still loading.")
        } else {
            val origin = shell.viewerDownloadOrigin()
            shell.transfers.downloads.submitViewerMedia(request.post, request.media, request.pageIndex, request.totalPages, origin)
            shell.transfers.showDownloads = true
        }
    },
    onClipEpisode = { post, clip ->
        shell.transfers.downloads.submitClip(post, clip)
        shell.transfers.showDownloads = true
    },
    onToggleLike = { post -> shell.toggleLikeAndSyncCodex(post) },
    onOpenCreatorProfile = { creator -> shell.openCreatorProfile(creator) },
    onApplyTag = { post, term, excluded ->
        if (excluded) tagActions.addExclude(post, term.toSearchTerm()) else tagActions.addInclude(post, term.toSearchTerm())
    },
    onRecoverMedia = { post, failedMedia, context, stillApplies ->
        workflow.recoverMedia(post, failedMedia, context.streamSource, context.queryHash, stillApplies)
    },
    onLoadMore = workflow::loadMore,
    onDismiss = {
        shell.clearViewerContext(search)
        shell.navController.popBackStack()
    },
    onRestorationUnavailable = {
        shell.clearViewerContext(search)
        shell.toast("Viewer session expired")
        shell.navController.popBackStack()
    },
)

private fun viewerScreenCallbacks(shell: TheoriaShell, search: SearchScope, workflow: ViewerRouteWorkflow) = ViewerScreenCallbacks(
    onDismissRelatedPosts = workflow.relatedShelves::dismiss,
    onRetryRelatedPosts = workflow.relatedShelves::retry,
    onShowRelatedPosts = workflow.relatedShelves::show,
    onRemoveFromCodex = shell.owners.codexCommands::removePost,
    onPlaybackModeSelected = { shell.owners.settings.onAction(SettingsAction.SetViewerPlaybackMode(it)) },
    onOrientationLockSelected = { shell.owners.settings.onAction(SettingsAction.SetViewerOrientationLock(it)) },
    onVideoQualitySelected = { shell.owners.settings.onAction(SettingsAction.SetChoice(SettingChoices.DefaultVideoQuality, it)) },
    onCommentOrderSelected = { shell.owners.settings.onAction(SettingsAction.SetCommentOrder(it)) },
    onSubtitleSizeAdjusted = { shell.owners.settings.onAction(SettingsAction.AdjustSubtitleSize(it)) },
    onGalleryReadingModeSelected = { postId, mode ->
        shell.scope.launch {
            val session = shell.routes.viewer.current?.session?.value
            if (session?.context?.streamSource == ViewerStreamSource.SERIES) shell.seriesReader?.setReadingMode(session, mode)
            else shell.data.galleryReadingModes.set(postId, mode)
        }
    },
    onPageLayoutSelected = { postId, layout ->
        shell.scope.launch {
            val session = shell.routes.viewer.current?.session?.value
            if (session?.context?.streamSource == ViewerStreamSource.SERIES) shell.seriesReader?.setPageLayout(session, layout)
            else shell.data.galleryReadingModes.setLayout(postId, layout)
        }
    },
    onVisiblePostChanged = workflow::recordVisiblePost,
    onVisibleMediaChanged = { post, viewedMediaNumber, pageOffset, session ->
        workflow.recordVisibleMediaProgress(post, viewedMediaNumber, session, pageOffset)
    },
    onPlaybackProgress = { post, progress, session -> workflow.recordPlaybackProgress(post, progress, session) },
    onOpenUrl = { url -> openInBrowser(shell.appContext, url) },
    onGoToSearch = {
        shell.clearViewerContext(search)
        shell.showSearch(search)
    },
    onOpenCreatorFallback = shell::launchOpenCreator,
    onShareSeriesEntry = shell::shareSeriesEntry,
)

@Composable
internal fun rememberRelatedShelfBinding(
    shell: TheoriaShell,
    state: StateFlow<RelatedPostsUiState>,
    controller: RelatedPostsRouteController,
): RelatedShelfBinding {
    val relatedState by state.collectAsStateWithLifecycle()
    return remember(controller, relatedState) {
        RelatedShelfBinding(relatedState, controller) { posts, index ->
            relatedState.requestOrNull?.seed?.let { seed -> shell.openRelatedViewer(seed, posts, index) }
        }
    }
}
