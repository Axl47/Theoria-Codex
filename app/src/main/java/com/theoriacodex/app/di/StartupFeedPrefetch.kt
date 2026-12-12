package com.theoriacodex.app.di

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import com.theoriacodex.app.TheoriaApplication
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.media.appLockOn
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.postMediaItems
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.buildRelatedFeedProjection
import com.theoriacodex.app.search.PostWatchPresentation
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.feedVisibleVideoRequests
import com.theoriacodex.app.search.filterSearchResults
import com.theoriacodex.app.search.hidesStillsOnPhone
import com.theoriacodex.app.search.postWatchPresentation
import com.theoriacodex.app.search.restoredSearchTarget
import com.theoriacodex.app.search.searchAnimationFilter
import com.theoriacodex.app.search.state.sources
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.app.ui.components.SEARCH_FEED_FAB_CONTEXT
import com.theoriacodex.app.ui.restoredHomeTab
import com.theoriacodex.app.viewer.FIRST_SCREEN_PREFETCH_CARDS
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.data.repository.QueryRepository
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.ReadingPositionRepository
import com.theoriacodex.data.repository.RecentsRepository
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.UiRestoreRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class StartupFeedPrefetch {
    val watch = mutableStateOf(PostWatchPresentation())
    private val host = CompletableDeferred<Unit>()
    private var work: Job? = null
    private var stopped = false

    fun hostCreated() = host.complete(Unit)

    @Synchronized
    fun schedule(scope: CoroutineScope, prefetch: suspend () -> (() -> Unit)?) {
        if (stopped || work != null) return
        work = scope.launch {
            runCatchingPreservingCancellation {
                host.await()
                val cancelPrefetch = prefetch() ?: return@runCatchingPreservingCancellation
                try {
                    awaitCancellation()
                } finally {
                    cancelPrefetch()
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        stopped = true
        work?.cancel()
    }
}

internal suspend fun prefetchStartupFeedVideos(
    appContext: Context,
    queryRepository: QueryRepository,
    uiRestoreRepository: UiRestoreRepository,
    settingsRepository: SettingsRepository,
    searchFirstPage: FirstPageStore,
    availableSources: suspend () -> Set<SourceKey>,
    readingPositions: ReadingPositionRepository,
    recents: RecentsRepository,
): (() -> Unit)? {
    if (appLockOn(appContext) || appContext.isMediaNetworkMetered()) return null
    val requests = startupFirstScreenVideoRequests(
        queryRepository, uiRestoreRepository, settingsRepository, searchFirstPage, availableSources,
        readingPositions, recents,
        onWatch = { (appContext as? TheoriaApplication)?.startupFeedPrefetch?.watch?.value = it },
    )
    if (requests.isEmpty()) return null
    val playback = (appContext as? VideoPlaybackInfrastructureOwner)?.videoPlaybackInfrastructure ?: return null
    currentCoroutineContext().ensureActive()
    playback.prefetchFirstScreen(requests)
    return playback::stopStartupFeedPrefetch
}

internal suspend fun startupFirstScreenVideoRequests(
    queryRepository: QueryRepository,
    uiRestoreRepository: UiRestoreRepository,
    settingsRepository: SettingsRepository,
    searchFirstPage: FirstPageStore,
    availableSources: suspend () -> Set<SourceKey>,
    readingPositions: ReadingPositionRepository,
    recents: RecentsRepository,
    nowMs: () -> Long = System::currentTimeMillis,
    onWatch: (PostWatchPresentation) -> Unit = {},
): List<VideoPlaybackRequest> = coroutineScope {
    if (restoredHomeTab(uiRestoreRepository.getLastTab()) != TopLevelDestination.Search) return@coroutineScope emptyList()
    val positions = async { readingPositions.snapshot() }
    val sources = availableSources()
    val target = restoredSearchTarget(queryRepository, sources)
    val fabState = uiRestoreRepository.getFeedFabRestoreStates()[SEARCH_FEED_FAB_CONTEXT]
    if (hasDeferredVisibilityFilters(fabState, target.query)) return@coroutineScope emptyList()
    val posts = searchFirstPage.load(target.executionKey)
    if (posts.isEmpty()) return@coroutineScope emptyList()
    val settings = settingsRepository.observeSettings().first()
    val allowedSources = target.sourceScope.sources(settings.runtime.enabledSources, sources)
    val canonical = posts.filter { it.id.source in allowedSources }
    val anchor = uiRestoreRepository.getSearchScrollState(target.executionKey)?.firstVisibleItemIndex ?: 0
    if (anchor >= canonical.size) return@coroutineScope emptyList()
    val visible = visibleStartupPosts(canonical, target.query, nowMs())
    val projection = buildRelatedFeedProjection(canonical, visible, RelatedPostsUiState.Idle)
    val start = projection.gridIndexForCanonicalIndex(anchor)
    val cards = visible.drop(start).take(FIRST_SCREEN_PREFETCH_CARDS)
    if (cards.isEmpty()) return@coroutineScope emptyList()
    val watch = startupWatchPresentation(cards, positions.await(), recents)
    onWatch(watch)
    feedVisibleVideoRequests(cards.indices.toList(), cards, watch)
}

private suspend fun startupWatchPresentation(
    cards: List<Post>,
    readingPositions: List<ReadingPosition>,
    recents: RecentsRepository,
): PostWatchPresentation {
    val ids = cards.mapTo(mutableSetOf()) { it.id }
    val positions = readingPositions.filter { it.postId in ids }
    val watch = postWatchPresentation(positions, emptyList())
    val needsHistory = cards.any { post ->
        val page = watch.positions[post.id]?.mediaNumber
        page != null && page > postMediaItems(post).size
    }
    if (!needsHistory) return watch
    val watched = recents.observeWatchedPosts().first().filter { it.post.id in ids }
    return postWatchPresentation(positions, watched)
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
    query: Query,
    nowMs: Long,
): List<Post> {
    val filters = SearchVisibilityFilters(
        animatedOnly = query.hidesStillsOnPhone,
        dateRange = query.dateRange?.boundsAt(nowMs),
    )
    return filterSearchResults(posts, filters, likedPostIds = emptySet(), savedPostIds = emptySet())
}
