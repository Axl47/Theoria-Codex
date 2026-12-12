package com.theoriacodex.app.di

import android.content.Context
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.media.appLockOn
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.filterSearchResults
import com.theoriacodex.app.search.hidesStillsOnPhone
import com.theoriacodex.app.search.restoredSearchTarget
import com.theoriacodex.app.search.searchAnimationFilter
import com.theoriacodex.app.search.state.sources
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.app.ui.components.SEARCH_FEED_FAB_CONTEXT
import com.theoriacodex.app.ui.restoredHomeTab
import com.theoriacodex.app.viewer.FIRST_SCREEN_PREFETCH_CARDS
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.feedPreviewPlayback
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.data.repository.QueryRepository
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.UiRestoreRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun launchStartupFeedPrefetch(
    scope: CoroutineScope,
    launched: AtomicBoolean,
    awaitDependencies: suspend () -> Unit,
    runWhenHostCreated: (() -> Unit) -> Unit,
    prefetch: suspend () -> Unit,
) {
    scope.launch {
        runCatchingPreservingCancellation {
            awaitDependencies()
            runWhenHostCreated {
                if (!launched.compareAndSet(false, true)) return@runWhenHostCreated
                scope.launch {
                    runCatchingPreservingCancellation { prefetch() }
                }
            }
        }
    }
}

internal suspend fun prefetchStartupFeedVideos(
    appContext: Context,
    queryRepository: QueryRepository,
    uiRestoreRepository: UiRestoreRepository,
    settingsRepository: SettingsRepository,
    searchFirstPage: FirstPageStore,
    availableSources: () -> Set<SourceKey>,
    nowMs: () -> Long = System::currentTimeMillis,
) {
    if (appLockOn(appContext) || appContext.isMediaNetworkMetered()) return
    runCatchingPreservingCancellation {
        val requests = startupFirstScreenVideoRequests(
            queryRepository = queryRepository,
            uiRestoreRepository = uiRestoreRepository,
            settingsRepository = settingsRepository,
            searchFirstPage = searchFirstPage,
            availableSources = availableSources(),
            nowMs = nowMs,
        )
        if (requests.isEmpty()) return@runCatchingPreservingCancellation
        val infrastructure = (appContext as? VideoPlaybackInfrastructureOwner)?.videoPlaybackInfrastructure ?: return@runCatchingPreservingCancellation
        infrastructure.prefetchFirstScreen(requests)
    }
}

internal suspend fun startupFirstScreenVideoRequests(
    queryRepository: QueryRepository,
    uiRestoreRepository: UiRestoreRepository,
    settingsRepository: SettingsRepository,
    searchFirstPage: FirstPageStore,
    availableSources: Set<SourceKey>,
    nowMs: () -> Long = System::currentTimeMillis,
): List<VideoPlaybackRequest> {
    if (restoredHomeTab(uiRestoreRepository.getLastTab()) != TopLevelDestination.Search) return emptyList()
    val target = restoredSearchTarget(queryRepository, availableSources)
    val fabState = uiRestoreRepository.getFeedFabRestoreStates()[SEARCH_FEED_FAB_CONTEXT]
    if (hasDeferredVisibilityFilters(fabState, target.query)) return emptyList()
    val posts = searchFirstPage.load(target.executionKey)
    if (posts.isEmpty()) return emptyList()
    val settings = settingsRepository.observeSettings().first()
    val allowedSources = target.sourceScope.sources(settings.runtime.enabledSources, availableSources)
    val visible = visibleStartupPosts(posts, allowedSources, target.query, nowMs())
    val startIndex = uiRestoreRepository.getSearchScrollState(target.executionKey)?.firstVisibleItemIndex?.coerceAtLeast(0) ?: 0
    return firstScreenVideoRequests(visible, startIndex, FIRST_SCREEN_PREFETCH_CARDS)
}

private fun hasDeferredVisibilityFilters(fabState: FeedFabRestoreState?, query: Query): Boolean {
    if (fabState == null) return false
    if (fabState.hideLiked || fabState.hideSaved || fabState.hideWatched) return true
    if (query.mode == QueryMode.Source(SourceKey.NHENTAI)) return false
    val animation = fabState.searchAnimationFilter(query.mode)
    return !AnimatedDurationRange(animation.durationMinBucket, animation.durationMaxBucket).isFullRange
}

private fun visibleStartupPosts(
    posts: List<Post>,
    allowedSources: Set<SourceKey>,
    query: Query,
    nowMs: Long,
): List<Post> {
    val scoped = posts.filter { it.id.source in allowedSources }
    val filters = SearchVisibilityFilters(
        animatedOnly = query.hidesStillsOnPhone,
        dateRange = query.dateRange?.boundsAt(nowMs),
    )
    return filterSearchResults(scoped, filters, likedPostIds = emptySet(), savedPostIds = emptySet())
}

internal fun firstScreenVideoRequests(
    posts: List<Post>,
    startIndex: Int,
    cardLimit: Int,
): List<VideoPlaybackRequest> {
    if (cardLimit <= 0 || posts.isEmpty() || startIndex >= posts.size) return emptyList()
    return posts.subList(startIndex, minOf(startIndex + cardLimit, posts.size))
        .mapNotNull { post -> post.feedPreviewPlayback(metered = false) }
}
