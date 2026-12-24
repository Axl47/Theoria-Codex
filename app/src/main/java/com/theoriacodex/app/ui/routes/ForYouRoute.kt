package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.codex.ChosenCodex
import com.theoriacodex.app.media.MediaDurationCoordinator
import com.theoriacodex.app.recommend.ForYouCoordinator
import com.theoriacodex.app.recommend.ForYouDeckCallbacks
import com.theoriacodex.app.recommend.ForYouDeckScreen
import com.theoriacodex.app.recommend.ForYouDeckViewModel
import com.theoriacodex.app.recommend.ForYouDeckWiring
import com.theoriacodex.app.recommend.ForYouEnvironment
import com.theoriacodex.app.recommend.ForYouLevel
import com.theoriacodex.app.recommend.ForYouPlayPost
import com.theoriacodex.app.recommend.ForYouMedia
import com.theoriacodex.app.recommend.ForYouScreenConfig
import com.theoriacodex.app.related.loadedPosts
import com.theoriacodex.app.related.requestOrNull
import com.theoriacodex.app.triage.TriageCardSupport
import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.app.ui.components.feedDurations
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.ui.components.sourceIds
import com.theoriacodex.app.ui.components.withSourceIds
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.time.LocalDate

internal data class ForYouRouteConfig(
    val settings: AppSettings,
    val availableSources: Set<SourceKey>,
    val creatorBrowsing: CreatorBrowsing,
    val marks: FeedMarks,
    val resolveUnknownAnimatedDurations: Boolean,
    val isSearchSaved: (Query) -> Boolean,
    val shown: Boolean,
)

internal class ForYouRouteServices(
    val coordinator: ForYouCoordinator,
    val wiring: () -> ForYouDeckWiring,
    val mediaDurationCoordinator: MediaDurationCoordinator,
    val pixivUgoiraClient: PixivUgoiraClient?,
    val recoverPostMedia: suspend (Post, ImageRef) -> Post?,
)

internal class ForYouRouteCallbacks(
    val onOpenPost: (level: ForYouLevel, post: PostId, scrollOffsetHint: Int) -> Unit,
    val onPlayPost: ForYouPlayPost,
    val onOpenRelated: (seed: Post, posts: List<Post>, index: Int) -> Unit,
    val onPickCodex: (post: Post, onPick: (ChosenCodex) -> Unit) -> Unit,
    val onSaveSearch: (Query) -> Unit,
    val onOpenSourceAccounts: () -> Unit,
    val onShowMessage: (String) -> Unit,
    val onSelectProfile: (profileId: String) -> Unit,
    val onGoToSearch: () -> Unit,
)

@Composable
internal fun ForYouRoute(
    services: ForYouRouteServices,
    config: ForYouRouteConfig,
    fabRestoreState: FeedFabRestoreState,
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit,
    callbacks: ForYouRouteCallbacks,
    onOwnerAvailable: (ForYouDeckViewModel) -> Unit = {},
) {
    val owner = viewModel<ForYouDeckViewModel>(key = FOR_YOU_ROUTE_OWNER_KEY) {
        ForYouDeckViewModel(services.coordinator, services.wiring())
    }
    val currentOnOwnerAvailable by rememberUpdatedState(onOwnerAvailable)
    SideEffect { currentOnOwnerAvailable(owner) }

    val sortMode = remember(fabRestoreState.sortMode) { SortMode.entries.firstOrNull { it.name == fabRestoreState.sortMode } ?: SortMode.NEWEST }
    val media = ForYouMedia.of(fabRestoreState.animatedOnly, fabRestoreState.stillsOnly)
    FollowForYouEnvironment(owner, config, fabRestoreState, sortMode, media)
    val showMessage by rememberUpdatedState(callbacks.onShowMessage)
    LaunchedEffect(owner) { owner.messages.collect { showMessage(it) } }

    val levels by owner.levels.collectAsStateWithLifecycle()
    val level = levels.last()
    val feed by level.feed.collectAsStateWithLifecycle()
    val viewerFeed by owner.viewerFeedChanges.collectAsStateWithLifecycle(owner.viewerFeed)
    val durationPosts = remember(feed.posts, viewerFeed.relatedPosts) {
        (feed.posts + viewerFeed.relatedPosts.loadedPosts).distinctBy(Post::id)
    }
    val duration = rememberMediaDurationRouteBinding(
        coordinator = services.mediaDurationCoordinator,
        routeName = "for-you",
        ownerKey = FOR_YOU_DURATION_OWNER_KEY,
        contentIdentity = level.id,
        posts = durationPosts,
        resolveInBackground = config.resolveUnknownAnimatedDurations,
    )
    val durations = duration.owner.feedDurations(duration.states, config.resolveUnknownAnimatedDurations)
    val environment = rememberFeedCardEnvironment(services.pixivUgoiraClient, emptyMap(), durations, owner::resolvePost)
    val support = remember(environment, owner, services.recoverPostMedia) {
        TriageCardSupport(environment, resolvePostById = owner::resolvePost) { post, failed ->
            services.recoverPostMedia(post, failed)?.also(owner::rememberResolvedPost)
        }
    }
    val related = rememberFeedRelatedShelf(viewerFeed.relatedPosts, owner.related) { posts, index ->
        viewerFeed.relatedPosts.requestOrNull?.let { request -> callbacks.onOpenRelated(request.seed, posts, index) }
    }
    val grid = fabRestoreState.grid
    val screenConfig = remember(sortMode, media, grid, config.creatorBrowsing, durations, support, config.isSearchSaved) {
        ForYouScreenConfig(sortMode, media, grid, config.creatorBrowsing, durations, support, config.isSearchSaved)
    }
    ForYouDeckScreen(
        owner = owner,
        config = screenConfig,
        related = related,
        callbacks = rememberDeckCallbacks(callbacks, fabRestoreState, onFabRestoreStateChange),
    )
}

@Composable
private fun FollowForYouEnvironment(
    owner: ForYouDeckViewModel,
    config: ForYouRouteConfig,
    restore: FeedFabRestoreState,
    sortMode: SortMode,
    media: ForYouMedia,
) {
    val selectedSources = remember(restore.source, config.availableSources) {
        val ids = restore.sourceIds
        config.availableSources.filterTo(mutableSetOf()) { it.id in ids }
    }
    val kept = remember(config.marks) { config.marks.liked + config.marks.saved + config.marks.pendingLikes }
    var day by remember { mutableStateOf(LocalDate.now()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { day = LocalDate.now() }
    LaunchedEffect(owner, day, config.shown, config.settings, config.availableSources, selectedSources, sortMode, media, restore.grid, kept) {
        if (!config.shown) return@LaunchedEffect
        owner.synchronize(
            ForYouEnvironment(config.settings, selectedSources, sortMode, media, restore.grid, kept, config.creatorBrowsing),
        )
    }
}

@Composable
private fun rememberDeckCallbacks(
    callbacks: ForYouRouteCallbacks,
    restore: FeedFabRestoreState,
    onRestoreChange: (FeedFabRestoreState) -> Unit,
): ForYouDeckCallbacks {
    val current by rememberUpdatedState(callbacks)
    val currentRestore by rememberUpdatedState(restore)
    val currentOnRestoreChange by rememberUpdatedState(onRestoreChange)
    return remember {
        val change = { update: FeedFabRestoreState.() -> FeedFabRestoreState -> currentOnRestoreChange(currentRestore.update()) }
        ForYouDeckCallbacks(
            onSelectProfile = { current.onSelectProfile(it) },
            onSelectSources = { sources -> change { withSourceIds(sources.map { it.id }) } },
            onSelectSort = { sort -> change { copy(sortMode = sort.name) } },
            onAnimatedOnlyChange = { animatedOnly -> change { copy(animatedOnly = animatedOnly, stillsOnly = false) } },
            onStillsOnlyChange = { stillsOnly -> change { copy(stillsOnly = stillsOnly, animatedOnly = false) } },
            onResetFilters = { change { copy(sortMode = null, animatedOnly = false, stillsOnly = false) } },
            onGridChange = { grid -> change { copy(grid = grid) } },
            onOpenPost = { level, post, scrollOffsetHint -> current.onOpenPost(level, post, scrollOffsetHint) },
            onPlayPost = { level, post, owns -> current.onPlayPost(level, post, owns) },
            onPickCodex = { post, onPick -> current.onPickCodex(post, onPick) },
            onSaveSearch = { current.onSaveSearch(it) },
            onOpenSourceAccounts = { current.onOpenSourceAccounts() },
            onGoToSearch = { current.onGoToSearch() },
        )
    }
}

private const val FOR_YOU_DURATION_OWNER_KEY = "for-you-duration-owner"
private const val FOR_YOU_ROUTE_OWNER_KEY = "for-you-route-owner"
