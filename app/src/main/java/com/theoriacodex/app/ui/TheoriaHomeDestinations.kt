package com.theoriacodex.app.ui

import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.components.ProvidePostActions
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import com.theoriacodex.app.series.SeriesTabDestination
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.codex.LocalQuickSave
import com.theoriacodex.app.codex.QuickSave
import com.theoriacodex.app.media.reconnections
import com.theoriacodex.app.recommend.ForYouDeckWiring
import com.theoriacodex.app.recommend.ForYouLevel
import com.theoriacodex.app.related.relatedViewerContext
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.state.SearchEffect
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.ui.components.FOR_YOU_FEED_FAB_CONTEXT
import com.theoriacodex.app.ui.components.SEARCH_FEED_FAB_CONTEXT
import com.theoriacodex.app.ui.routes.BrowsingDestinationState
import com.theoriacodex.app.ui.routes.BrowsingDestinationStateBoundary
import com.theoriacodex.app.ui.routes.ForYouRoute
import com.theoriacodex.app.ui.routes.ForYouRouteCallbacks
import com.theoriacodex.app.ui.routes.ForYouRouteConfig
import com.theoriacodex.app.ui.routes.ForYouRouteServices
import com.theoriacodex.app.ui.routes.SearchRoute
import com.theoriacodex.app.ui.routes.searchRouteOwner
import com.theoriacodex.app.ui.routes.SearchRouteCallbacks
import com.theoriacodex.app.ui.routes.SearchRouteConfig
import com.theoriacodex.app.ui.trails.isTrailSearchSaved
import com.theoriacodex.app.ui.trails.saveTrailSearch
import com.theoriacodex.app.ui.trails.shellTrailSources
import com.theoriacodex.app.ui.trails.trailSpec
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.RecentSearchKind
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun HomePager(shell: TheoriaShell) {
    SearchOwnerForTagEdits(shell)
    val pagerState = shell.navigation.pagerState
    val forYouGrid = shell.feedFabRestoreRegistry.state(FOR_YOU_FEED_FAB_CONTEXT)?.grid == true
    ReportsLaunchContent(settledTab = { TopLevelDestination.entries[pagerState.settledPage] }) {
        ProvideFeedMotion(pagerState) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                userScrollEnabled = tabSwipeEnabled(pagerState.settledPage, forYouGrid),
                flingBehavior = topLevelPagerFling(pagerState),
            ) { page ->
                val destination = TopLevelDestination.entries[page]
                val shown = remember(pagerState, destination) { { tabShown(destination, pagerState.targetPage, pagerState.settledPage) } }
                CompositionLocalProvider(LocalTabShown provides shown) {
                    when (destination) {
                        TopLevelDestination.Search -> SearchDestination(shell)
                        TopLevelDestination.ForYou -> ForYouDestination(shell)
                        TopLevelDestination.Library -> LibraryDestination(shell)
                        TopLevelDestination.Series -> SeriesTabDestination(shell)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchOwnerForTagEdits(shell: TheoriaShell) {
    val search = shell.routes.home
    if (!search.awaitsOwner) return
    val owner = searchRouteOwner(shell.features.search, shell.features.relatedPosts)
    LaunchedEffect(owner) {
        shell.routes.publishSearch(search, owner)
        owner.onAction(SearchAction.Restore)
    }
}

@Composable
internal fun SearchDestination(shell: TheoriaShell, search: SearchScope = shell.routes.home, initial: SearchAction? = null) {
    val routes = shell.routes
    BrowsingDestinationStateBoundary(shell.data, shell.sources) { state ->
        val fabRestoreState = shell.feedFabRestoreRegistry.state(SEARCH_FEED_FAB_CONTEXT) ?: return@BrowsingDestinationStateBoundary
        ProvidePostActions(
            toggleLike = { post -> shell.feedLikeAction(ViewerStreamSource.SEARCH, search)(post) },
            saveToCodex = { post -> shell.requestSaveToCodex(post, searchQuery = search.current?.state?.value?.query?.applied) },
        ) {
            SearchRoute(
                initial = initial,
                coordinator = shell.features.search,
                relatedPostsLoader = shell.features.relatedPosts,
                mediaDurationCoordinator = shell.features.mediaDurationCoordinator,
                pixivUgoiraClient = shell.sources.pixivUgoiraClient,
                config = searchRouteConfig(shell, state).copy(
                    omnibox = { rememberSearchOmniboxEntries(shell, state, search) },
                    newPosts = rememberNewPostsSeen(shell.data),
                ),
                fabRestoreState = fabRestoreState,
                onFabRestoreStateChange = { updated -> shell.feedFabRestoreRegistry.update(SEARCH_FEED_FAB_CONTEXT, updated) },
                callbacks = SearchRouteCallbacks(
                    onBack = if (initial != null) ({ shell.navController.popBackStack() }) else null,
                    onOpenSavedSearch = { shell.openSearch(it.search, scope = search) },
                    onPlaySavedSearch = { shell.playSavedSearch(it, search) },
                    onSaveSearch = shell.owners.savedSearches::save,
                    onUpdateSavedSearch = { saved, search -> shell.owners.savedSearches.update(saved.id, search) },
                    onManageSavedSearches = { shell.overlays.showSavedSearchManagement = true },
                    onOpenSourceAccounts = { shell.owners.settings.onAction(SettingsAction.OpenCustomSites) },
                    onSetSourceWeights = { sources, weights -> shell.owners.settings.onAction(SettingsAction.SetSourceWeights(sources, weights)) },
                    onOpenViewer = { effect -> shell.openSearchViewer(effect, search) },
                    onShowMessage = { message -> Toast.makeText(shell.appContext, message, Toast.LENGTH_SHORT).show() },
                    onAddFavoriteTag = shell.addFavoriteTags,
                    onRemoveFavoriteTag = shell.removeFavoriteTags,
                    onRenameFavoriteTag = shell.renameFavoriteTags,
                ),
                onOwnerAvailable = { owner -> routes.publishSearch(search, owner) },
            )
        }
    }
}

private fun searchRouteConfig(shell: TheoriaShell, state: BrowsingDestinationState) = SearchRouteConfig(
    savedSearches = shell.savedSearches,
    marks = state.feedMarks(shell.pendingLikePostIds[state.activeProfile.profileId].orEmpty()),
    settings = state.settings,
    availableSources = state.availableSources,
    favoriteTags = state.favoriteTags,
    resolveUnknownAnimatedDurations = state.settings.contentFilters.resolveUnknownAnimatedDurations,
)

private suspend fun TheoriaShell.openSearchViewer(effect: SearchEffect.OpenViewer, search: SearchScope) {
    val query = search.current?.state?.value?.query?.applied
    val launch = suspend { channel: ViewerChannelStart? ->
        openFeedViewer(
            ViewerStreamSource.SEARCH,
            FeedViewerLaunch(effect.posts, effect.context, effect.liveSearchBinding, effect.visibilityFilters),
            saveContext = false,
            singleTop = !effect.liveSearchBinding,
            saveQuery = query?.takeUnless { effect.fromTypedId },
            search = search,
            channel = channel,
        )
    }
    if (!effect.startsChannel) return launch(null)
    val owns = if (navigation.currentRoute == AppRoute.BranchSearch) channelOrigin() else channelOriginOn(TopLevelDestination.Search) ?: return
    channelStart.launchReplacing { launch(ViewerChannelStart(owns)) }
}

@Composable
private fun ForYouDestination(shell: TheoriaShell) {
    val quickSave = LocalQuickSave.current
    val writes = rememberTriageHandOff()
    val shown by rememberTabShown()
    BrowsingDestinationStateBoundary(shell.data, shell.sources) { state ->
        val fabRestoreState = shell.feedFabRestoreRegistry.state(FOR_YOU_FEED_FAB_CONTEXT) ?: return@BrowsingDestinationStateBoundary
        ProvidePostActions(
            toggleLike = { post -> shell.feedLikeAction(ViewerStreamSource.FOR_YOU)(post) },
            saveToCodex = { post -> shell.requestSaveToCodex(post, fromForYou = true) },
        ) {
            ForYouRoute(
                services = ForYouRouteServices(
                    coordinator = shell.features.forYou,
                    wiring = { shell.forYouWiring(quickSave, writes.viewModelScope) },
                    mediaDurationCoordinator = shell.features.mediaDurationCoordinator,
                    pixivUgoiraClient = shell.sources.pixivUgoiraClient,
                    recoverPostMedia = shell.features.search::recoverPostMedia,
                ),
                config = ForYouRouteConfig(
                    settings = state.settings,
                    availableSources = state.availableSources,
                    creatorBrowsing = state.creatorBrowsing,
                    marks = state.feedMarks(shell.pendingLikePostIds[state.activeProfile.profileId].orEmpty()),
                    resolveUnknownAnimatedDurations = state.settings.contentFilters.resolveUnknownAnimatedDurations,
                    isSearchSaved = { query -> shell.savedSearches.isTrailSearchSaved(query) },
                    shown = shown,
                ),
                fabRestoreState = fabRestoreState,
                onFabRestoreStateChange = { updated -> shell.feedFabRestoreRegistry.update(FOR_YOU_FEED_FAB_CONTEXT, updated) },
                callbacks = ForYouRouteCallbacks(
                    onOpenPost = shell::openForYouPost,
                    onPlayPost = shell::playForYouPost,
                    onOpenRelated = shell::openForYouRelated,
                    onPickCodex = { post, onPick -> shell.pendingSave.request(listOf(post), fromForYou = true, onPick = onPick) },
                    onSaveSearch = shell::saveTrailSearch,
                    onOpenSourceAccounts = { shell.owners.settings.onAction(SettingsAction.OpenCustomSites) },
                    onShowMessage = { message -> Toast.makeText(shell.appContext, message, Toast.LENGTH_SHORT).show() },
                    onSelectProfile = { id -> shell.owners.settings.onAction(SettingsAction.SetActiveProfile(id)) },
                    onGoToSearch = { shell.navigation.showTab(TopLevelDestination.Search) },
                ),
                onOwnerAvailable = shell.routes::publishForYou,
            )
        }
    }
}

private fun TheoriaShell.forYouWiring(quickSave: QuickSave, writeScope: CoroutineScope) = ForYouDeckWiring(
    actions = ShellTriageActions(this),
    quickSave = quickSave,
    trails = { request, animatedOnly -> trailSpec(request, shellTrailSources(), SearchVisibilityFilters(animatedOnly = animatedOnly)) },
    relatedLoader = features.relatedPosts,
    writeScope = writeScope,
    reconnections = sources.networkOnline.reconnections(),
    verdicts = data.forYouVerdicts,
    copiesOf = data.fileMirrors::copiesOf,
    pictures = features.pictureTags,
    dials = data.forYouLaneDials,
    likeness = features.pictureLikeness,
    descriptions = features.descriptionSearch,
)

private fun TheoriaShell.openForYouPost(level: ForYouLevel, post: PostId, scrollOffsetHint: Int) {
    scope.launch { launchForYouPost(level, post, scrollOffsetHint) }
}

private fun TheoriaShell.playForYouPost(level: ForYouLevel, post: PostId, owns: () -> Boolean) {
    val origin = channelOriginOn(TopLevelDestination.ForYou) ?: return
    channelStart.launchReplacing { launchForYouPost(level, post, 0, ViewerChannelStart { owns() && origin() }) }
}

private suspend fun TheoriaShell.launchForYouPost(level: ForYouLevel, post: PostId, scrollOffsetHint: Int, channel: ViewerChannelStart? = null) {
    val posts = level.feed.value.posts
    val index = posts.indexOfFirst { it.id == post }.takeIf { it >= 0 } ?: return
    val context = ViewerLaunchContext(level.id, index, ViewerStreamSource.FOR_YOU, scrollOffsetHint)
    openFeedViewer(
        ViewerStreamSource.FOR_YOU,
        FeedViewerLaunch(posts, context, liveSearchBinding = true, visibilityFilters = SearchVisibilityFilters()),
        saveContext = false,
        singleTop = false,
        saveQuery = level.query,
        channel = channel,
    )
}

private fun TheoriaShell.openForYouRelated(seed: Post, posts: List<Post>, index: Int) {
    scope.launch {
        openFeedViewer(
            ViewerStreamSource.FOR_YOU,
            FeedViewerLaunch(posts, relatedViewerContext(seed, index), liveSearchBinding = false, visibilityFilters = SearchVisibilityFilters()),
            saveContext = false,
            singleTop = false,
        )
    }
}
