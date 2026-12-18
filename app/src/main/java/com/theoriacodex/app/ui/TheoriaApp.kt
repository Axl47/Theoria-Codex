package com.theoriacodex.app.ui

import com.theoriacodex.app.imagelookup.ImageLookupHost
import android.net.Uri
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.theoriacodex.app.source.creatorBrowsing
import com.theoriacodex.app.ui.routes.browsingMetadataOwner
import androidx.compose.runtime.setValue
import com.theoriacodex.domain.adapter.CreatorBrowsing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import androidx.compose.runtime.LaunchedEffect
import com.theoriacodex.app.TheoriaApplication
import com.theoriacodex.app.di.StartupFeedPrefetch
import com.theoriacodex.app.search.state.SearchUiState
import kotlinx.coroutines.flow.StateFlow
import com.theoriacodex.app.search.state.SearchRestorationUiState
import androidx.compose.runtime.produceState
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.app.source.inPresentationOrder
import com.theoriacodex.app.source.startSourceHealthCheck
import com.theoriacodex.app.source.startupCheckSources
import com.theoriacodex.app.source.sourceIssues
import com.theoriacodex.app.source.clearSource
import com.theoriacodex.app.source.sourcesOwning
import com.theoriacodex.app.source.SourceHealth
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import com.theoriacodex.app.ui.routes.activeRecommendationProfile
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import com.theoriacodex.app.tags.PostTagSavedTags
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.currentBackStackEntryAsState
import com.theoriacodex.app.ui.components.PostMenuActions
import com.theoriacodex.app.ui.components.PostQueueActions
import com.theoriacodex.app.post.withLikeTargets
import com.theoriacodex.app.ui.components.sharePostLink
import com.theoriacodex.app.media.copyPostTagsToClipboard
import com.theoriacodex.app.media.copyTextToClipboard
import com.theoriacodex.app.appshell.AppShellUiState
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.codex.SaveToCodexSheet
import com.theoriacodex.app.codex.ChosenCodex
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.ui.undo.ProvideUndoSlot
import com.theoriacodex.app.ui.undo.UndoSlot
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.ui.navigation.LocalTriageOpener
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.tags.PostTagContextProvider
import com.theoriacodex.app.ui.routes.ActiveProfileCoordinationEffect
import com.theoriacodex.app.ui.routes.CredentialRecoveryOverlay
import com.theoriacodex.app.ui.routes.SaveToCodexDestinationStateBoundary
import com.theoriacodex.app.ui.theme.TheoriaNightTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

@Composable
private fun rememberPostTagSavedTags(shell: TheoriaShell): PostTagSavedTags = remember(shell) {
    PostTagSavedTags(
        saved = shell.data.settingsRepository.observeSettings().map { settings ->
            settings.favoriteTagsByProfile[settings.activeRecommendationProfile().profileId].orEmpty()
                .mapNotNullTo(mutableSetOf()) { entry -> entry.tags.singleOrNull()?.let { entry.source to it } }
        }.distinctUntilChanged(),
        add = shell.addFavoriteTag,
        remove = { source, tag -> shell.removeFavoriteTags(source, listOf(tag)) },
    )
}

@Composable
internal fun TheoriaAppContent(
    appContainer: TheoriaAppContainer,
    viewerSessionOwner: ViewerSessionRetentionViewModel,
    appShellOwner: AppShellViewModel,
    incomingUri: Uri? = null,
    onIncomingUriConsumed: (Uri) -> Unit = {},
) {
    val undo = viewModel(key = "undo-slot") { UndoSlotOwner() }.slot
    ProvideUndoSlot(undo) {
        TheoriaAppShellContent(appContainer, viewerSessionOwner, appShellOwner, incomingUri, onIncomingUriConsumed)
    }
}

private class UndoSlotOwner : ViewModel() {
    val slot = UndoSlot(viewModelScope)
}

@Composable
internal fun StartupFeedDestinationEffect(
    startup: StartupFeedPrefetch,
    route: String?,
    tab: String,
    search: StateFlow<SearchUiState>?,
) {
    var openedSearch by remember(startup) { mutableStateOf(false) }
    LaunchedEffect(startup, route, tab, search) {
        if (route == null || route == AppRoute.Viewer && openedSearch) return@LaunchedEffect
        if (route == AppRoute.Home && tab == TopLevelDestination.Search.route) {
            openedSearch = true
            val first = search?.first { it.restoration is SearchRestorationUiState.Failed || it.firstLoadSettled }
                ?: return@LaunchedEffect
            if (first.restoration !is SearchRestorationUiState.Failed && first.content.results.isNotEmpty()) return@LaunchedEffect
        }
        startup.stop()
    }
}

private val SearchUiState.firstLoadSettled: Boolean
    get() = restoration is SearchRestorationUiState.Restored &&
        (content.results.isNotEmpty() || !loading &&
            (!content.hasExecutedSearch || hasPendingChanges || content.error != null || content.statuses.isNotEmpty()))

@Composable
private fun TheoriaAppShellContent(
    appContainer: TheoriaAppContainer,
    viewerSessionOwner: ViewerSessionRetentionViewModel,
    appShellOwner: AppShellViewModel,
    incomingUri: Uri?,
    onIncomingUriConsumed: (Uri) -> Unit,
) {
    val shell = rememberTheoriaShell(appContainer, viewerSessionOwner, appShellOwner)
    ShellOwnerHosts(shell)
    val appShellState by appShellOwner.state.collectAsStateWithLifecycle()
    shell.overlays.codexActionTargetId?.let { id ->
        TheoriaNightTheme {
            CompositionLocalProvider(
                *libraryTransferLocals(shell.transfers),
                LocalTriageOpener provides rememberTriageOpener(shell),
            ) {
                key(id) { CodexLibraryDestination(shell, actionCodexId = id) }
            }
        }
    }
    ShellStartupEffects(shell)
    ShellIncomingUriEffects(shell, appShellState, incomingUri, onIncomingUriConsumed)
    val backStackEntry by shell.navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    (shell.appContext as? TheoriaApplication)?.let { app ->
        if (currentRoute == AppRoute.Viewer) DisposableEffect(app) {
            app.videoPlaybackInfrastructure.viewerCovering(true)
            onDispose { app.videoPlaybackInfrastructure.viewerCovering(false) }
        }
        StartupFeedDestinationEffect(app.startupFeedPrefetch, currentRoute, shell.navigation.homeTabRoute, shell.routes.home.current?.state)
    }
    ShellUsageEffect(shell, currentRoute, backStackEntry?.arguments?.getString("codexId"))
    PagerScrollFocusEffect(shell.navigation.pagerState)
    ShellFollowAndSettingsEffects(shell)
    HomeTabEffects(shell, currentRoute)
    ShellPlatformEffects(shell, currentRoute)
    ActiveProfileCoordinationEffect(
        settingsRepository = shell.data.settingsRepository,
        onProfileChanged = { profile ->
            shell.features.viewerQueue.belongTo(profile.profileId)
            runCatchingPreservingCancellation { shell.workflows.likesCodexSync.ensureProfileCodex(profile) }
                .onFailure { Diagnostics.report("startup", "The profile's Likes Codex could not be created", it) }
        },
    )
    val savedTags = rememberPostTagSavedTags(shell)
    val search = shell.routes.searchFor(backStackEntry)
    ShellCompositionLocals(shell) {
        com.theoriacodex.app.codex.SavedCodexSession {
            PostTagContextProvider(
                search.current?.state,
                shell.features.search::fetchSearchTermCounts,
                search.postTagSearchActions, savedTags,
                shell.features.search::tagVideoCount, shell.features.search::fetchTagVideoCounts,
                shell.features.search.suggestions::sourceTagSuggestions,
            ) {
                TheoriaNightTheme {
                    ShellOverlaySheets(shell)
                    TheoriaNavigationSurface(shell, currentRoute)
                    ShellLiftOverlay(shell)
                    ShellHiddenTagsSheet(shell)
                    ShellDialogs(shell, appShellState)
                }
            }
        }
    }
}

@Composable
private fun ShellOverlaySheets(shell: TheoriaShell) {
    val overlays = shell.overlays
    ImageLookupHost(shell)
    if (overlays.showSavedSearchManagement) {
        val context = com.theoriacodex.app.ui.components.codexFeedFabContext(com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID)
        val news by remember { shell.data.uiRestoreRepository.observeSavedSearchNewPosts() }
            .collectAsStateWithLifecycle(com.theoriacodex.data.repository.SavedSearchNewPosts())
        shell.feedFabRestoreRegistry.state(context)?.let { restore ->
            com.theoriacodex.app.codex.SavedSearchesManagementSheet(
                shell.savedSearches, restore, { shell.feedFabRestoreRegistry.update(context, it) },
                shell.savedSearchActions,
                onDismiss = { overlays.showSavedSearchManagement = false },
                newCounts = news.marks.mapValues { it.value.newPostCount },
            )
        }
    }
    if (overlays.showFollowedCreators) {
        com.theoriacodex.app.creator.FollowedCreatorsSheet(
            owner = shell.owners.follows,
            onDismiss = { overlays.showFollowedCreators = false },
            onOpen = { creator ->
                overlays.showFollowedCreators = false
                shell.launchOpenCreator(creator)
            },
        )
    }
}

@Composable
internal fun rememberInstalledVersionCode(shell: TheoriaShell): Int =
    remember(shell.appContext) { installedAppVersionCode(shell.appContext) }

@Composable
private fun TheoriaNavigationSurface(shell: TheoriaShell, currentRoute: String?) {
    val navigation = shell.navigation
    val pagerState = navigation.pagerState
    val density = LocalDensity.current
    val windowHeightDp = LocalWindowInfo.current.containerSize.height / density.density
    val bottomBarWindowInsets = NavigationBarDefaults.windowInsets.only(WindowInsetsSides.Bottom)
    val bottomSystemInsetDp = with(density) { bottomBarWindowInsets.getBottom(this).toDp().value }
    val bottomNavigationSizing = remember(windowHeightDp, bottomSystemInsetDp) {
        calculateBottomNavigationSizing(windowHeightDp = windowHeightDp, bottomSystemInsetDp = bottomSystemInsetDp)
    }
    val tabReselects = remember { MutableSharedFlow<TopLevelDestination>(extraBufferCapacity = 1) }
    NewPostsCheckEffect(shell)
    val libraryHasNew = rememberSavedNewPosts(shell.data).isNotEmpty()
    val windowWidthDp = LocalWindowInfo.current.containerSize.width / density.density
    val barLift = (bottomNavigationSizing.totalHeightDp - bottomSystemInsetDp).coerceAtLeast(0f).dp
    val homeChrome: @Composable (@Composable (Modifier) -> Unit) -> Unit = { homeContent ->
        TheoriaNavigationChrome(
            selectedIndex = pagerState.currentPage.coerceIn(0, TopLevelDestination.entries.lastIndex),
            bottomBarHeight = bottomNavigationSizing.totalHeightDp.dp,
            bottomBarIconSize = bottomNavigationSizing.iconSizeDp.dp,
            bottomBarWindowInsets = bottomBarWindowInsets,
            destinations = TopLevelDestination.entries,
            marked = if (libraryHasNew) setOf(TopLevelDestination.Library) else emptySet(),
            windowWidthDp = windowWidthDp,
            onDestinationSelected = { selectTopLevelDestination(shell, it, tabReselects) },
            content = homeContent,
        )
    }
    TheoriaAdaptiveScaffold(
        snackbarHostState = shell.snackbarHostState,
        snackbarLift = if (currentRoute == AppRoute.Home && !useNavigationRail(windowWidthDp)) barLift else 0.dp,
        containerColor = if (currentRoute == AppRoute.Viewer) Color.Black else MaterialTheme.colorScheme.background,
    ) { contentModifier ->
        CompositionLocalProvider(LocalTabReselects provides tabReselects, *libraryTransferLocals(shell.transfers)) {
            SharedTransitionLayout(contentModifier) {
                TheoriaNavHost(shell, this, homeChrome)
            }
        }
    }
}

private fun selectTopLevelDestination(
    shell: TheoriaShell,
    destination: TopLevelDestination,
    tabReselects: MutableSharedFlow<TopLevelDestination>,
) {
    val navigation = shell.navigation
    val pagerState = navigation.pagerState
    val alreadyShowing = navigation.currentRoute == AppRoute.Home &&
        tabTap(destination, pagerState.targetPage, pagerState.settledPage, pagerState.isScrollInProgress) == TabTap.Reselect
    navigation.homeTabRoute = destination.route
    if (alreadyShowing) tabReselects.tryEmit(destination)
    else shell.scope.launch { navigateTopLevelDestination(navigation.navController, pagerState, destination) }
}

@Composable
private fun TheoriaNavHost(
    shell: TheoriaShell,
    sharedScope: androidx.compose.animation.SharedTransitionScope,
    homeChrome: @Composable (@Composable (Modifier) -> Unit) -> Unit,
) {
    SearchOriginEffect(shell.navController)
    TheoriaScreenHost(shell.navController, AppRoute.Home, Modifier.fillMaxSize()) {
        theoriaDestinations(shell, sharedScope, homeChrome)
    }
}

@Composable
private fun ShellDialogs(shell: TheoriaShell, appShellState: AppShellUiState) {
    if (shell.pendingSave.visible && shell.pendingSave.posts.isNotEmpty()) SaveToCodexOverlay(shell)
    ShellUpdateHost(shell, appShellState)
    LibraryTransferDialogs(
        shell.transfers,
        onOpenPost = { item -> shell.openDownloadedPost(item) },
        onOpenCodex = { id -> shell.navController.navigate(AppRoute.codexDetail(id)) },
        onOpenSeries = { id -> shell.navController.navigate(AppRoute.series(id)) },
    )
    CredentialRecoveryOverlay(
        owner = shell.owners.settings,
        recoveryState = shell.sources.accounts.recoveryState,
    ) { show ->
        if (show) CredentialRecoveryDialog(
            onDismiss = { shell.owners.settings.onAction(SettingsAction.DismissCredentialRecovery) },
            onReconnect = { shell.owners.settings.onAction(SettingsAction.ResetCredentialStore) },
        )
    }
}

@Composable
internal fun rememberPostMenuActions(shell: TheoriaShell): PostMenuActions {
    val metadata = browsingMetadataOwner(shell.data)
    val metadataState = metadata.state.collectAsStateWithLifecycle()
    val liked = remember(metadataState, shell) {
        derivedStateOf(structuralEqualityPolicy()) {
            val current = metadataState.value ?: return@derivedStateOf emptySet()
            current.likedPostIds.withLikeTargets(shell.likeTargets[current.settings.activeRecommendationProfile().profileId].orEmpty())
        }
    }
    val mutations = shell.owners.postMutations
    LaunchedEffect(metadata, mutations) {
        metadata.state.filterNotNull().collect { current ->
            mutations.settleLikes(current.settings.activeRecommendationProfile().profileId, current.likedPostIds)
        }
    }
    val creatorBrowsing = remember(shell) {
        shell.sources.availableSources.map { available -> shell.sources.registry.creatorBrowsing(available) }
    }.collectAsStateWithLifecycle(CreatorBrowsing.Empty)
    val queue = shell.features.viewerQueue
    val queued = remember(queue) { queue.entries.map { entries -> entries.map { it.post } } }
        .collectAsStateWithLifecycle(emptyList())
    return remember(shell, liked, creatorBrowsing, queued) {
        PostMenuActions(
            shell::openOriginalPost, { url -> openInBrowser(shell.appContext, url) }, shell::findOnOtherSites,
            share = { url -> sharePostLink(shell.appContext, url) },
            copyTags = { post -> if (!copyPostTagsToClipboard(shell.appContext, post)) shell.toast("Could not copy tags") },
            copyLink = { url ->
                if (copyTextToClipboard(shell.appContext, "post_url", url)) shell.recordPostUrlCopy() else shell.toast("Could not copy the link")
            },
            openCreator = shell::launchOpenCreator,
            openPostCreator = shell::launchOpenCreator,
            likedPostIds = liked,
            toggleLike = { post -> shell.toggleLikeAndSyncCodex(post) },
            saveToDevice = shell::requestSaveToDevice,
            saveToCodex = { post -> shell.requestSaveToCodex(post) },
            creatorBrowsing = creatorBrowsing,
            queue = PostQueueActions(queued, queue::playNext, queue::add, queue::remove, shell.owners.postMutations.feedback::add),
        )
    }
}

@Composable
private fun PendingCodexSave.rankedScores(relevance: Map<String, Double>): Map<String, Double> {
    val counts by remember(query) { searchSaves.observeSaves(query) }.collectAsStateWithLifecycle(emptyMap())
    return remember(relevance, query, counts) { searchSaves.boost(query, relevance) }
}

@Composable
private fun SaveToCodexOverlay(shell: TheoriaShell) {
    val pendingSave = shell.pendingSave
    val posts = pendingSave.posts
    val deleting by shell.owners.codexCommands.pendingDeletes.collectAsStateWithLifecycle()
    SaveToCodexDestinationStateBoundary(shell.data, posts, pendingSave.query) { state ->
        SaveToCodexSheet(
            profiles = state.settings.recommendationProfiles,
            initialProfileId = state.activeProfile.profileId,
            codicesByProfile = state.codicesByProfile.mapValues { (_, codices) -> codices.filterNot { it.codexId in deleting } },
            codexItemCounts = state.itemCounts,
            codexCoverCandidates = state.coverCandidates,
            relevanceScores = pendingSave.rankedScores(state.relevanceScores),
            librarySort = state.settings.codexLibrarySort,
            libraryUsage = state.libraryUsage,
            lastSavedAt = state.lastSavedAt,
            containingCodexIds = state.containingCodexIds,
            excludedCodexIds = pendingSave.excludedCodexIds,
            onCreateCodex = { profileId, name ->
                val pick = pendingSave.onPick
                if (pick != null) {
                    pick(ChosenCodex.New(name, profileId))
                } else {
                    val codexId = profileScopedCodexId(profileId)
                    val query = pendingSave.query
                    shell.owners.codexSaves.save(
                        codexId = codexId,
                        posts = posts,
                        cacheFullImage = state.settings.cache.cacheFullImageOnSave,
                        fromForYou = pendingSave.fromForYou,
                        newCollectionName = name,
                        profileId = shell.owners.settings.state.value.activeProfile.profileId,
                        onSaved = { pendingSave.searchSaves.record(query, codexId) },
                    )
                }
                pendingSave.clear()
            },
            onSelectCodex = { codexId ->
                val pick = pendingSave.onPick
                val name = state.codicesByProfile.values.flatten().firstOrNull { it.codexId == codexId }?.name
                if (pick != null && name != null) {
                    pick(ChosenCodex.Existing(codexId, name))
                } else {
                    val query = pendingSave.query
                    shell.owners.codexSaves.save(
                        codexId = codexId,
                        posts = posts,
                        cacheFullImage = state.settings.cache.cacheFullImageOnSave,
                        fromForYou = pendingSave.fromForYou,
                        profileId = shell.owners.settings.state.value.activeProfile.profileId,
                        onSaved = { pendingSave.searchSaves.record(query, codexId) },
                    )
                }
                pendingSave.clear()
            },
            onDismiss = pendingSave::clear,
        )
    }
}

@Composable
internal fun rememberSourceHealth(shell: TheoriaShell): SourceHealth {
    val outages = shell.sources.outages
    LaunchedEffect(shell) {
        startSourceHealthCheck(shell.scope, shell.sources.healthCheck) {
            val keyedSiteIds = shell.container.customSites.sites.value.filter { it.hasCredentials }.mapTo(HashSet()) { it.sourceId }
            startupCheckSources(shell.sources.availableSources.value.inPresentationOrder(), keyedSiteIds)
        }
        shell.scope.launch(kotlinx.coroutines.Dispatchers.IO) { shell.sources.warmConnections() }
        shell.scope.launch { runCatchingPreservingCancellation { shell.sources.pixivTokens.activeTokens() } }
    }
    val issues by produceState(emptyMap<SourceKey, HostOutageKind>(), outages) {
        val extensions = shell.container.extensionSites
        val extensionChanges = extensions?.siteChanges ?: flowOf(Unit)
        combine(outages.outages, shell.sources.availableSources, minuteTicks(), extensionChanges) { recorded, sources, _, _ ->
            val extensionSites = extensions?.sites()?.mapValues { it.value.hosts }.orEmpty()
            sourceIssues(recorded, sources, System.currentTimeMillis(), extensionSites)
        }.flowOn(kotlinx.coroutines.Dispatchers.Default).collect { value = it }
    }
    val passes = remember(outages) {
        outages.passes.transform { host ->
            val extensionSites = shell.container.extensionSites?.sites()?.mapValues { it.value.hosts }.orEmpty()
            sourcesOwning(host, shell.sources.availableSources.value, extensionSites).forEach { emit(it) }
        }.flowOn(kotlinx.coroutines.Dispatchers.Default)
    }
    var dismissedNotices by remember { mutableStateOf(emptySet<SourceKey>()) }
    LaunchedEffect(issues) { dismissedNotices = dismissedNotices intersect issues.keys }
    return remember(issues, shell, dismissedNotices) {
        SourceHealth(
            issues = issues,
            passes = passes,
            recheck = outages::clearSource,
            verify = { source -> shell.scope.launch { shell.owners.siteChecks.open(source) } },
            addKey = { source ->
                shell.container.customSites.requestKeyEntry(source.id)
                shell.owners.settings.onAction(SettingsAction.OpenCustomSites)
            },
            dismissedNotices = dismissedNotices,
            dismissNotices = { dismissedNotices = dismissedNotices + it },
        )
    }
}

private fun minuteTicks() = flow {
    while (true) {
        emit(Unit)
        delay(60_000L)
    }
}
