package com.theoriacodex.app.ui.routes

import com.theoriacodex.app.ui.markViewedNewPost
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.source.mediaLookupSources
import com.theoriacodex.app.statistics.statisticsCodexId
import com.theoriacodex.app.statistics.statisticsPostKey
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.di.SourceDependencies
import com.theoriacodex.app.media.OfflineMediaCoordinator
import com.theoriacodex.app.media.recoverRemoteMedia
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.statistics.statisticsTagsForPost
import com.theoriacodex.app.codex.SAVED_CODEX_ID
import com.theoriacodex.app.codex.isVirtualCodex
import com.theoriacodex.app.series.SeriesReader
import com.theoriacodex.app.series.isSeriesPeekQueryHash
import com.theoriacodex.app.series.seriesIdOf
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.ViewerPlaybackProgress
import com.theoriacodex.app.viewer.ViewerPostResolver
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.ViewerRestorationRequest
import com.theoriacodex.app.viewer.prepareViewerPostsForLaunch
import com.theoriacodex.data.repository.CodexPostOpen
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ViewerRouteWorkflow(
    private val data: DataDependencies,
    private val cacheScope: CoroutineScope,
    private val sources: SourceDependencies,
    private val feedOwner: (ViewerStreamSource) -> ViewerFeedOwner?,
    private val offlineMedia: OfflineMediaCoordinator,
    private val providerDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val series: SeriesReader? = null,
    private val recordings: Mutex = Mutex(),
) : ViewerPostResolver {
    override fun requiresResolution(post: Post): Boolean =
        offlineMedia.store.snapshot.value?.availablePostIds?.contains(post.id) != false && !offlineMedia.store.hasOfflineLocations(post)

    override fun resolve(session: ViewerSessionIdentity, postId: PostId): Flow<Post?> {
        val source = ViewerStreamSource.entries.firstOrNull { it.name == session.streamKey } ?: ViewerStreamSource.SEARCH
        if (source == ViewerStreamSource.SERIES) return checkNotNull(series).resolveUpdates(session.queryHash, postId)
        return flow { emit(resolvePost(postId, source)) }
    }

    suspend fun persistResolvedPost(resolvedPost: Post, streamSource: ViewerStreamSource) {
        val post = offlineMedia.withoutOfflineLocations(resolvedPost)
        val feed = feedOwner(streamSource)
        when {
            feed != null -> feed.rememberResolvedPost(post)
            streamSource == ViewerStreamSource.CODEX || streamSource == ViewerStreamSource.RECENTS -> {
                cacheScope.launch {
                    runCatchingPreservingCancellation {
                        data.codexRepository.updatePost(post)
                        data.cacheRepository.cacheThumbnail(post)
                    }
                }
            }
        }
    }

    fun sparseRemotePost(postId: PostId): Post? {
        if (sources.registry.adapterFor(postId.source) == null) return null
        return Post(
            id = postId,
            preview = ImageRef(null, null, null),
            full = null,
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
        )
    }

    suspend fun resolvePost(postId: PostId, streamSource: ViewerStreamSource): Post? {
        offlineMedia.find(postId)?.let { return it }
        val adapter = checkNotNull(sources.registry.adapterFor(postId.source)) {
            "${postId.source.displayName()} is unavailable"
        }
        val resolved = withContext(providerDispatcher) {
            sources.postResolutions.resolve(postId) { adapter.resolvePost(postId) }
        } ?: return null
        persistResolvedPost(resolved, streamSource)
        return resolved
    }

    suspend fun recoverMedia(
        post: Post,
        failedMedia: ImageRef,
        streamSource: ViewerStreamSource,
        queryHash: String? = null,
        stillApplies: () -> Boolean = { true },
    ): Post? {
        if (streamSource == ViewerStreamSource.SERIES) {
            return runCatchingPreservingCancellation { series?.resolve(queryHash, post.id) }.getOrNull()?.takeIf { stillApplies() }
        }
        val recovered = runCatchingExceptionsPreservingCancellation {
            withContext(providerDispatcher) { recoverRemoteMedia(sources.registry, post, failedMedia) }
        }.getOrNull() ?: return null
        if (!stillApplies()) return null
        persistResolvedPost(recovered, streamSource)
        return recovered
    }

    val relatedShelves = ViewerRelatedShelves(feedOwner)

    fun loadMore(streamSource: ViewerStreamSource) {
        feedOwner(streamSource)?.loadNextPage()
    }

    suspend fun preparePostsForLaunch(
        posts: List<Post>,
        context: ViewerLaunchContext,
    ): List<Post> {
        val offlineIds = offlineMedia.store.load().availablePostIds
        val selected = context.startIndex.coerceIn(0, posts.lastIndex.coerceAtLeast(0))
        val availablePosts = withContext(providerDispatcher) {
            posts.mapIndexed { index, post ->
                currentCoroutineContext().ensureActive()
                val portable = offlineMedia.withoutOfflineLocations(post)
                if (index in selected..selected + 1 && post.id in offlineIds) offlineMedia.find(post.id) ?: portable else portable
            }
        }
        return prepareViewerPostsForLaunch(availablePosts, context) { selectedPost ->
            runCatchingPreservingCancellation {
                resolvePost(selectedPost.id, context.streamSource)
            }.getOrNull()
        }
    }

    suspend fun restoreSession(request: ViewerRestorationRequest): ViewerSession? {
        offlineMedia.store.load()
        val identity = request.session
        val streamSource = identity.streamKey
            ?.let { name -> ViewerStreamSource.entries.firstOrNull { source -> source.name == name } }
            ?: return null
        if (streamSource == ViewerStreamSource.RELATED) return null
        val selectedId = request.selectedPostId ?: return null
        if (streamSource == ViewerStreamSource.SERIES) {
            val id = seriesIdOf(identity.queryHash) ?: return null
            val peek = isSeriesPeekQueryHash(identity.queryHash)
            return series?.session(
                id, selectedId.sourcePostId, request.selectedMediaIndex, identity.value,
                startPositionMs = request.selectedPositionMs, forcePeek = peek,
            )?.copy(mediaLookup = sources.registry.mediaLookupSources())
        }
        val restoredContext = data.uiRestoreRepository.observeViewerLaunchContext()
            .first()
            ?.takeIf { context ->
                context.streamSource == streamSource &&
                    (identity.queryHash == null || context.queryHash == identity.queryHash)
            }
            ?: ViewerLaunchContext(
                queryHash = identity.queryHash.orEmpty(),
                startIndex = 0,
                streamSource = streamSource,
                scrollOffsetHint = 0,
            )
        val allowSparseSiblings = streamSource == ViewerStreamSource.RECENTS &&
            restoredContext.queryHash.startsWith(STATS_LIST_QUERY_HASH_PREFIX)
        val posts = restoreOrderedPosts(request, selectedId, allowSparseSiblings) ?: return null
        val selectedIndex = posts.indexOfFirst { it.id == selectedId }
        if (selectedIndex < 0) return null
        return ViewerSession(
            posts = preparePostsForLaunch(posts, restoredContext.copy(startIndex = selectedIndex)),
            context = restoredContext.copy(
                startIndex = selectedIndex,
                recentsSection = request.recentsSection ?: restoredContext.recentsSection,
            ),
            liveSearchBinding = false,
            sessionId = identity.value,
            saveQuery = data.recentsRepository.observeSearches().first().firstOrNull { it.queryHash == restoredContext.queryHash }?.query,
            initialMediaIndices = savedMediaIndices(request.recentsSection ?: recentPostSectionForViewer(restoredContext)) +
                (selectedId to request.selectedMediaIndex),
            mediaLookup = sources.registry.mediaLookupSources(),
        )
    }

    private suspend fun restoreOrderedPosts(
        request: ViewerRestorationRequest,
        selectedId: PostId,
        allowSparseSiblings: Boolean,
    ): List<Post>? {
        val recentPosts = data.recentsRepository.observeWatchedPosts().first().associate { it.post.id to it.post }
        val orderedIds = request.orderedPostIds.ifEmpty { listOf(selectedId) }.distinct()
        val restored = linkedMapOf<PostId, Post>()
        for (postId in orderedIds) {
            val post = data.codexRepository.getPost(postId) ?: recentPosts[postId] ?: offlineMedia.find(postId)
                ?: sparseRemotePost(postId).takeIf { allowSparseSiblings && postId != selectedId }
            if (post != null) restored[postId] = post
        }
        val selected = restored[selectedId]
        if (selected == null || request.selectedMediaIndex >= selected.media.size.coerceAtLeast(1)) {
            resolvePostWithoutSaving(selectedId)?.let { restored[selectedId] = it }
        }
        return orderedIds.mapNotNull(restored::get).takeIf { selectedId in restored }
    }

    suspend fun prepareResumableSession(
        session: ViewerSession,
        startOver: Boolean = false,
    ): ViewerSession {
        val posts = session.posts
        val context = session.context
        val index = context.startIndex.coerceIn(0, posts.lastIndex)
        val selected = posts[index]
        val section = recentPostSectionForViewer(context)
        val mediaIndices = savedMediaIndices(section)
        val mediaNumber = if (startOver) 1 else (mediaIndices[selected.id] ?: 0) + 1
        val prepared = preparePostsForLaunch(posts, context).toMutableList()
        if (mediaNumber > prepared[index].media.size.coerceAtLeast(1)) {
            resolvePostWithoutSaving(selected.id)?.let { prepared[index] = it }
        }
        if (startOver) {
            runCatchingPreservingCancellation {
                data.readingPositions.record(ReadingPosition(selected.id, section, 1, System.currentTimeMillis()))
            }
        }
        return session.copy(
            posts = prepared,
            initialMediaIndices = mediaIndices + (selected.id to mediaNumber - 1),
        )
    }

    private suspend fun savedMediaIndices(section: RecentPostSection): Map<PostId, Int> =
        runCatchingPreservingCancellation {
            data.readingPositions.snapshot().filter { it.section == section }
                .associate { it.postId to it.mediaNumber - 1 }
        }.getOrDefault(emptyMap())

    suspend fun resolvePostWithoutSaving(postId: PostId): Post? = withTimeoutOrNull(15_000L) {
        offlineMedia.find(postId)
            ?: runCatchingPreservingCancellation {
                withContext(providerDispatcher) {
                    sources.registry.adapterFor(postId.source)?.let { adapter ->
                        sources.postResolutions.resolve(postId) { adapter.resolvePost(postId) }
                    }
                }
            }.getOrNull()
    }

    fun withFeedOwner(owner: (ViewerStreamSource) -> ViewerFeedOwner?) =
        ViewerRouteWorkflow(data, cacheScope, sources, owner, offlineMedia, providerDispatcher, series, recordings)

    suspend fun awaitRecordings() = recordings.withLock { }

    suspend fun recordVisiblePost(
        post: Post,
        viewedMediaNumber: Int,
        session: ViewerSession?,
    ) = withContext(NonCancellable) {
        recordings.withLock {
            data.markViewedNewPost(post, session, session?.let(::feedCopies).orEmpty())
            if (recordSeriesPage(post, viewedMediaNumber, session)) return@withLock
            val activeProfileId = runCatchingPreservingCancellation {
                data.settingsRepository.observeSettings().first().activeProfileId
            }.getOrDefault(DEFAULT_MAIN_PROFILE_ID)
            val openedCodexId = statisticsCodexId(session?.context)
            val codexName = openedCodexId?.let { codexId ->
                runCatchingPreservingCancellation { data.codexRepository.observeCodex(codexId).first()?.name }.getOrNull()
            }
            val origin = historyOrigin(session?.context)
            recordReadingPosition(post, viewedMediaNumber, session)
            runCatchingPreservingCancellation { data.statisticsRepository.recordPostAvailable(post) }
            val codexOpen = openedCodexId?.let { codexId ->
                CodexPostOpen(
                    codexId, statisticsPostKey(post.id),
                    post.title?.takeIf(String::isNotBlank) ?: "${post.id.source.displayName()} ${post.id.sourcePostId}",
                    codexName,
                )
            }
            val profileId = openedCodexId?.let { ProfileLibraryIds.statisticsOwner(it, activeProfileId) } ?: activeProfileId
            runCatchingPreservingCancellation {
                data.statisticsRepository.recordWatchedPost(
                    profileId = profileId,
                    source = post.id.source,
                    tags = statisticsTagsForPost(post),
                    codexOpen = codexOpen,
                )
            }
            data.recentsRepository.recordWatchedPost(
                post = offlineMedia.withoutOfflineLocations(post),
                origin = origin,
                originQueryHash = session?.context?.queryHash,
                section = recentPostSectionForViewer(session?.context),
                viewedMediaNumber = viewedMediaNumber,
            )
        }
    }

    suspend fun recordVisibleMediaProgress(
        post: Post,
        viewedMediaNumber: Int,
        session: ViewerSession?,
        pageOffset: Float? = null,
    ) = withContext(NonCancellable) {
        recordings.withLock {
            if (recordSeriesPage(post, viewedMediaNumber, session, pageOffset)) return@withLock
            val origin = historyOrigin(session?.context)
            recordReadingPosition(post, viewedMediaNumber, session)
            runCatchingPreservingCancellation {
                data.recentsRepository.recordWatchedMediaProgress(
                    post = offlineMedia.withoutOfflineLocations(post),
                    origin = origin,
                    originQueryHash = session?.context?.queryHash,
                    section = recentPostSectionForViewer(session?.context),
                    viewedMediaNumber = viewedMediaNumber,
                )
            }
        }
    }

    suspend fun recordPlaybackProgress(post: Post, progress: ViewerPlaybackProgress, session: ViewerSession) {
        recordSeriesProgress(session) { recordPlaybackProgress(it, post, progress) }
    }

    private fun feedCopies(session: ViewerSession): Map<PostId, Set<PostId>>? =
        feedOwner(session.context.streamSource)?.viewerFeed?.takeIf { it.queryHash == session.context.queryHash }?.copies

    private fun recordSeriesPage(post: Post, page: Int, session: ViewerSession?, pageOffset: Float? = null): Boolean =
        recordSeriesProgress(session) { recordPageProgress(it, post, page, pageOffset) }

    private fun recordSeriesProgress(session: ViewerSession?, record: SeriesReader.(ViewerSession) -> Unit): Boolean {
        if (session?.series == null) return false
        series?.record(session)
        return true
    }

    private suspend fun recordReadingPosition(post: Post, mediaNumber: Int, session: ViewerSession?) {
        runCatchingPreservingCancellation {
            data.readingPositions.record(
                ReadingPosition(post.id, recentPostSectionForViewer(session?.context), mediaNumber, System.currentTimeMillis()),
            )
        }
    }
}

internal fun historyOrigin(context: ViewerLaunchContext?): ViewerStreamSource =
    context?.streamSource?.takeUnless { it == ViewerStreamSource.TRAIL } ?: ViewerStreamSource.SEARCH

internal fun recentPostSectionForViewer(context: ViewerLaunchContext?): RecentPostSection {
    val origin = context?.streamSource ?: ViewerStreamSource.SEARCH
    return context?.recentsSection ?: RecentPostSection.fromOrigin(origin)
}

internal class ViewerRelatedShelves(private val feedOwner: (ViewerStreamSource) -> ViewerFeedOwner?) {
    fun show(source: ViewerStreamSource, post: Post) {
        feedOwner(source)?.related?.show(post)
    }

    fun dismiss(source: ViewerStreamSource) {
        feedOwner(source)?.related?.clear()
    }

    fun retry(source: ViewerStreamSource) {
        feedOwner(source)?.related?.retry()
    }

    companion object {
        val SOURCES = setOf(ViewerStreamSource.SEARCH, ViewerStreamSource.FOR_YOU, ViewerStreamSource.CREATOR_PROFILE)
    }
}

internal const val STATS_LIST_QUERY_HASH_PREFIX = "stats-list:"

internal fun ViewerLaunchContext.removableCodexId(): String? = queryHash.removePrefix("codex:").takeIf { id ->
    streamSource == ViewerStreamSource.CODEX && id != queryHash && id != SAVED_CODEX_ID && !isVirtualCodex(id) && ProfileLibraryIds.holdsItems(id)
}
