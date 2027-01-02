package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.comments.CommentsLoading
import com.theoriacodex.app.comments.PostCommentsController
import com.theoriacodex.domain.model.keepingListingDataOf
import com.theoriacodex.app.comments.UnsupportedCommentsLoader
import com.theoriacodex.app.ui.state.RouteStateOwner
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerChromeState
import com.theoriacodex.app.viewer.state.ViewerEffect
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.ViewerPlaybackMode
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus
import com.theoriacodex.app.viewer.state.loadingChapterPages
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.ViewerQueueEntry
import com.theoriacodex.app.viewer.state.queueOwner
import com.theoriacodex.app.viewer.state.ViewerReduction
import com.theoriacodex.app.viewer.state.ViewerSourceFacts
import com.theoriacodex.app.viewer.state.closingPresentation
import com.theoriacodex.app.viewer.state.reduceViewer
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.app.viewer.state.viewerChannelNowMs
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.app.media.admission.MediaAdmission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.channels.ReceiveChannel
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

fun interface ViewerPostResolver {
    fun resolve(session: ViewerSessionIdentity, postId: PostId): Flow<Post?>
    fun requiresResolution(post: Post): Boolean = false
}

class ViewerViewModel(
    savedStateHandle: SavedStateHandle,
    private val postResolver: ViewerPostResolver,
    mediaPrefetcher: ViewerMediaPrefetcher,
    private val playbackModeProvider: () -> ViewerPlaybackMode,
    scopeOverride: CoroutineScope? = null,
    commentsLoader: CommentsLoading = UnsupportedCommentsLoader,
    admission: MediaAdmission = MediaAdmission.shared,
    private val queue: ViewerQueue = ViewerQueue(),
) : ViewModel(), RouteStateOwner<ViewerUiState, ViewerAction, ViewerEffect.Route> {
    private val lock = Any()
    private val workScope = scopeOverride ?: viewModelScope
    private val effectChannel = Channel<ViewerEffect.Route>(capacity = Channel.BUFFERED)
    private val resolutionJobs = mutableMapOf<PostId, Job>()
    private val recordedVisiblePosts = mutableSetOf<PostId>()
    private val firstMediaShown = MutableStateFlow(false)
    private var lastCurrentPostId: PostId? = null

    private val savedState = ViewerSavedState(savedStateHandle)
    private val mutableState = MutableStateFlow(savedState.restoredViewerState())
    override val state: StateFlow<ViewerUiState> = mutableState.asStateFlow()
    private val mutableChrome = MutableStateFlow(ViewerChromeState())
    val chrome: StateFlow<ViewerChromeState> = mutableChrome.asStateFlow()
    override val effects: Flow<ViewerEffect.Route> = effectChannel.receiveAsFlow()
    private val mutableSession = MutableStateFlow<ViewerSession?>(null)
    @Volatile private var reportingSession: ViewerSession? = null
    @Volatile private var watchedThrough: PostId? = null
    @Volatile private var lastResolutionMs = 0L
    private val visit = MutableStateFlow(ViewerVisit(mutableState.value.currentMedia?.key))
    val session: StateFlow<ViewerSession?> = mutableSession.asStateFlow()

    val comments = PostCommentsController(commentsLoader, workScope, beforeFirstFetch = ::awaitFirstMediaShown)
    private val prefetches = ViewerPrefetchCoordinator(
        lock = lock,
        mediaPrefetcher = mediaPrefetcher,
        admission = admission,
        workScope = workScope,
        state = mutableState::value,
        awaitFirstMediaShown = ::awaitFirstMediaShown,
        awaitCurrentSettled = ::awaitCurrentSettled,
        onShape = ::onAction,
    )

    suspend fun followQueue() {
        queue.entries.collect { entries -> onAction(queueChanged(entries)) }
    }

    private fun queueChanged(entries: List<ViewerQueueEntry>) = ViewerAction.QueueChanged(
        entries, mutableSession.value?.resolutionRequiredPostIds(entries.map { it.post }, ::requiresResolution).orEmpty(),
    )

    val pendingRestoration: ViewerSessionIdentity?
        get() = state.value.takeIf { current -> current.pages.isEmpty() }?.session

    val restorationRequest: ViewerRestorationRequest?
        get() = pendingRestoration?.let(savedState::restorationRequest)

    override fun onAction(action: ViewerAction) {
        if (action is ViewerAction.QueuePrefetch) {
            prefetches.queuePrefetch(action.requests)
            return
        }
        if (action is ViewerAction.RequestPageResolution && !mayResolve(action.postId)) return
        val before: ViewerUiState
        val reduction: ViewerReduction
        synchronized(lock) {
            if (action is ViewerAction.ReplaceSession) resetSessionWork(action)
            val nowMs = viewerChannelNowMs()
            before = mutableState.value
            val step = reduceViewer(before, mutableChrome.value, action, nowMs) { reduced ->
                if (action is ViewerAction.ReplaceSession) replacedSession(before, reduced, action, queue.entries.value, nowMs) else reduced
            }
            reduction = step.reduction
            mutableChrome.value = step.chrome
            mutableState.value = reduction.state
            noteVisit(reduction.state)
            if (reduction.state !== before) savedState.persist(reduction.state, mutableSession.value?.context?.recentsSection)
            noteFirstMediaShown(reduction.state)
        }
        reduction.effects.forEach(::handleEffect)
        if (neighboursMayHaveMoved(action, before, reduction.state)) {
            reconcileResolutionLookahead()
            showComments()
        }
    }

    private fun neighboursMayHaveMoved(action: ViewerAction, before: ViewerUiState, after: ViewerUiState): Boolean =
        action is ViewerAction.SelectPage || action is ViewerAction.Navigate || action is ViewerAction.ReplaceSession ||
            action is ViewerAction.AppendPosts || action is ViewerAction.IncludeRelatedPosts ||
            after.currentPage?.post?.id != before.currentPage?.post?.id || after.queue != before.queue || after.queueOwner != before.queueOwner

    private fun replacedSession(
        before: ViewerUiState, replaced: ViewerReduction, action: ViewerAction.ReplaceSession, shared: List<ViewerQueueEntry>, nowMs: Long,
    ): ViewerReduction {
        val started = if (action.session != before.session || before.pages.isEmpty()) {
            reduceViewerState(replaced.state, ViewerAction.SetPlaybackMode(startingPlaybackMode(replaced.state.series)), nowMs)
        } else replaced
        val queued = reduceViewerState(started.state, queueChanged(shared), nowMs)
        val earlier = if (started === replaced) replaced.effects else replaced.effects.filterIsInstance<ViewerEffect.ConsumeQueue>() + started.effects
        return queued.copy(effects = earlier + queued.effects)
    }

    private fun mayResolve(postId: PostId): Boolean {
        val current = mutableState.value
        return current.series !is ViewerSeries.Watching || postId == current.currentPage?.post?.id || postId == current.nextEpisodeId()
    }

    private fun ViewerUiState.nextEpisodeId(): PostId? {
        if (watchedThrough == null || currentPage?.post?.id != watchedThrough) return null
        val navigation = viewerPostNavigation(this)
        return navigation.pages.getOrNull(navigation.currentIndex + 1)?.post?.id
    }

    private fun noteWatchedPoint(post: Post, progress: ViewerPlaybackProgress) {
        val current = state.value
        if (current.series !is ViewerSeries.Watching || current.currentPage?.post?.id != post.id || watchedThrough == post.id) return
        val leadMs = viewerNextEpisodeLeadMs(current.controls.playback.playbackRate, lastResolutionMs)
        if (progress.durationMs <= 0 || progress.durationMs - progress.positionMs > leadMs) return
        watchedThrough = post.id
        reconcileResolutionLookahead()
    }

    private fun startingPlaybackMode(series: ViewerSeries?): ViewerPlaybackMode =
        if (series is ViewerSeries.Watching) ViewerPlaybackMode.NEXT else playbackModeProvider()

    private fun showComments() {
        val current = state.value
        current.currentPage?.post?.let(comments::show)
        viewerPostNavigation(current).neighbours.forEach { page -> comments.show(page.post) }
    }

    private fun resetSessionWork(action: ViewerAction.ReplaceSession) {
        if (action.session != mutableState.value.session) {
            recordedVisiblePosts.clear()
            firstMediaShown.value = false
            lastCurrentPostId = null
            watchedThrough = null
            lastResolutionMs = 0L
            startVisit(mutableState.value.currentMedia?.key)
            comments.reset()
        }
        cancelSessionJobs()
    }

    private fun noteFirstMediaShown(state: ViewerUiState) {
        if (state.currentMediaSettled) firstMediaShown.value = true
    }

    fun replaceSession(session: ViewerSession) {
        val isNewLaunch = state.value.session != session.toViewerSessionIdentity()
        mutableSession.value = session
        reportingSession = session
        onAction(session.toReplaceViewerSessionAction(::requiresResolution))
        if (isNewLaunch) {
            val target = session.focusComment
            val post = session.posts.getOrNull(session.context.startIndex)
            if (target != null && post != null) comments.focus(post, target)
        }
    }

    fun reportSource(session: ViewerSession, facts: ViewerSourceFacts) {
        val current = mutableSession.value ?: return
        if (current.sessionId == session.sessionId) onAction(ViewerAction.SourceChanged(current.toViewerSessionIdentity(), facts))
    }

    fun appendSessionPosts(session: ViewerSession, basis: List<PostId>, posts: List<Post>) {
        val current = mutableSession.value ?: return
        if (current.sessionId != session.sessionId) return
        val stream = state.value.stream
        val added = if (stream === basis) posts else newViewerPosts(stream, posts)
        if (added.isEmpty()) return
        onAction(
            ViewerAction.AppendPosts(
                session = current.toViewerSessionIdentity(),
                posts = added,
                resolutionRequiredPostIds = current.resolutionRequiredPostIds(added, ::requiresResolution),
                initialMediaIndices = current.initialMediaIndices,
            ),
        )
    }

    fun includeRelatedPosts(seedId: PostId, posts: List<Post>) {
        val current = mutableSession.value ?: return
        onAction(
            ViewerAction.IncludeRelatedPosts(
                session = current.toViewerSessionIdentity(),
                seedId = seedId,
                posts = posts,
                resolutionRequiredPostIds = current.resolutionRequiredPostIds(posts, ::requiresResolution),
                initialMediaIndices = current.initialMediaIndices,
            ),
        )
    }

    private fun requiresResolution(post: Post): Boolean = postResolver.requiresResolution(post)

    fun applyResolvedPost(resolved: Post, recovered: Boolean = false) {
        if (mutableSession.value == null) return
        val listed = state.value.pages.firstOrNull { page -> page.post.id == resolved.id }?.post ?: return
        val post = resolved.keepingListingDataOf(listed)
        synchronized(lock) {
            prefetches.forget(post.id)
            if (recovered) resolutionJobs.remove(post.id)?.cancel()
        }
        state.value.session?.let { identity ->
            onAction(ViewerAction.ResolutionCompleted(identity, post, System.currentTimeMillis(), recovered))
        }
    }

    fun recordVisiblePost(
        identity: ViewerSessionIdentity,
        post: Post,
        viewedMediaNumber: Int,
        record: suspend (Post, Int, ViewerSession) -> Unit,
    ) {
        val current = synchronized(lock) {
            val active = mutableSession.value ?: return
            if (active.toViewerSessionIdentity() != identity ||
                state.value.pages.none { it.post.id == post.id } || !recordedVisiblePosts.add(post.id)
            ) return
            active
        }
        workScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatchingPreservingCancellation { record(post, viewedMediaNumber, current) }
        }
    }

    fun recordVisibleMedia(
        post: Post,
        viewedMediaNumber: Int,
        pageOffset: Float?,
        record: suspend (Post, Int, Float?, ViewerSession) -> Unit,
    ) {
        val current = mutableSession.value ?: return
        if (state.value.currentPage?.post?.id != post.id) return
        workScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatchingPreservingCancellation { record(post, viewedMediaNumber, pageOffset, current) }
        }
    }

    fun recordPlaybackProgress(
        post: Post,
        progress: ViewerPlaybackProgress,
        from: ViewerSessionIdentity?,
        record: suspend (Post, ViewerPlaybackProgress, ViewerSession) -> Unit,
    ) {
        val current = state.value
        if (from != null && from.value != current.session?.value) return
        noteWatchedPoint(post, progress)
        if (current.currentPage?.post?.id == post.id) current.session?.let { savedState.savePosition(it, post.id, progress.positionMs) }
        val reporting = reportingSession ?: return
        if (reporting.posts.none { it.id == post.id } && state.value.pages.none { it.post.id == post.id }) return
        workScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatchingPreservingCancellation { record(post, progress, reporting) }
        }
    }

    fun clearSession(retainPresentation: Boolean = false) {
        synchronized(lock) {
            cancelSessionJobs()
            recordedVisiblePosts.clear()
            firstMediaShown.value = false
            lastCurrentPostId = null
            watchedThrough = null
            lastResolutionMs = 0L
            comments.reset()
            mutableSession.value = null
            val current = mutableState.value
            mutableChrome.value = ViewerChromeState(visible = !retainPresentation)
            mutableState.value = if (retainPresentation) current.closingPresentation() else ViewerUiState.Empty.copy(visit = current.visit, blockers = current.blockers)
            noteVisit(mutableState.value)
            savedState.clearSavedState()
        }
    }

    private fun handleEffect(effect: ViewerEffect) {
        if (effect.session != state.value.session) return
        when (effect) {
            is ViewerEffect.ResolvePost -> launchResolution(effect)
            is ViewerEffect.ConsumeQueue -> effect.entryIds.forEach(queue::consume)
            is ViewerEffect.Route -> effectChannel.trySend(effect)
        }
    }

    private fun reconcileResolutionLookahead() {
        val current = state.value
        val session = current.session ?: return
        val navigation = viewerPostNavigation(current)
        val neighbours = if (current.series is ViewerSeries.Watching) {
            listOfNotNull(navigation.pages.getOrNull(navigation.currentIndex + 1)?.takeIf { it.post.id == current.nextEpisodeId() })
        } else {
            navigation.neighbours
        }
        val desired = setOfNotNull(current.currentPage?.post?.id) + neighbours.map { it.post.id }
        val obsolete = synchronized(lock) {
            val collectingLateServers = current.pages.filter { it.resolution.status == ViewerResolutionStatus.RESOLVED }.mapTo(HashSet()) { it.post.id }
            resolutionJobs.keys.filter { it !in desired && it !in collectingLateServers }
                .onEach { resolutionJobs.remove(it)?.cancel() }
        }
        obsolete.forEach { postId -> onAction(ViewerAction.ResolutionCancelled(session, postId)) }
        requestCurrentPageResolution(current)
        neighbours
            .filter { it.resolution.status == ViewerResolutionStatus.IDLE }
            .forEach { onAction(ViewerAction.RequestPageResolution(it.post.id)) }
    }

    private fun requestCurrentPageResolution(current: ViewerUiState) {
        val page = current.currentPage ?: return
        val postId = page.post.id
        val returning = postId != lastCurrentPostId
        lastCurrentPostId = postId
        val status = page.resolution.status
        val wanted = status == ViewerResolutionStatus.IDLE ||
            (returning && status == ViewerResolutionStatus.FAILED && page.resolution.recoverable)
        if (wanted) onAction(ViewerAction.RequestPageResolution(postId))
    }

    private fun launchResolution(effect: ViewerEffect.ResolvePost) {
        workScope.launchSessionJob(lock, resolutionJobs, effect.postId) {
            awaitResolutionTurn(effect.postId)
            onAction(ViewerAction.ResolutionStarted(effect.session, effect.postId))
            val started = TimeSource.Monotonic.markNow()
            val updates = postResolver.resolve(effect.session, effect.postId).map { Result.success(it) }.catch { emit(Result.failure(it)) }.buffer(Channel.UNLIMITED).produceIn(this)
            runCatchingPreservingCancellation {
                val outcome = withTimeoutOrNull(viewerResolutionTimeoutMs(state.value.series)) {
                    Result.success(updates.firstOffering(state.value.controls.episode.streamLabel))
                } ?: throw java.io.IOException("Post resolution timed out")
                val resolved = outcome.getOrThrow()
                coroutineContext.ensureActive()
                if (resolved == null) {
                    onAction(
                        ViewerAction.ResolutionFailed(
                            session = effect.session,
                            postId = effect.postId,
                            message = "Post was deleted",
                            recoverable = false,
                        )
                    )
                } else if (resolved.id != effect.postId) {
                    onAction(
                        ViewerAction.ResolutionFailed(
                            session = effect.session,
                            postId = effect.postId,
                            message = "Provider returned a different post",
                            recoverable = false,
                        )
                    )
                } else {
                    applyResolvedPost(resolved)
                    lastResolutionMs = started.elapsedNow().inWholeMilliseconds
                    for (later in updates) later.getOrNull()?.takeIf { it.id == effect.postId }?.let(::applyResolvedPost)
                }
            }.onFailure { error ->
                onAction(
                    ViewerAction.ResolutionFailed(
                        session = effect.session,
                        postId = effect.postId,
                        message = error.message ?: "Could not resolve this post",
                        recoverable = true,
                    )
                )
            }
            updates.cancel()
        }
    }

    private suspend fun ReceiveChannel<Result<Post?>>.firstOffering(streamLabel: String?): Post? {
        var post = receive().getOrThrow()
        while (streamLabel != null && post?.media.orEmpty().none { media -> media.streams.any { it.label == streamLabel } }) {
            post = receiveCatching().getOrNull()?.getOrNull() ?: break
        }
        return post
    }

    private fun noteVisit(state: ViewerUiState) = synchronized(visit) {
        if (visit.value.media != state.currentMedia?.key) startVisit(state.currentMedia?.key)
    }

    private fun startVisit(media: ViewerMediaKey?) = synchronized(visit) {
        visit.value.end()
        visit.value = ViewerVisit(media)
    }

    private suspend fun awaitCurrentSettled() {
        while (true) {
            val current = visit.value
            if (mutableState.value.currentMediaSettled || current.expired.value) return
            current.startLimit(workScope)
            combine(mutableState, visit, current.expired) { state, now, expired ->
                state.currentMediaSettled || now !== current || expired
            }.first { it }
        }
    }

    private suspend fun awaitFirstMediaShown() {
        if (firstMediaShown.value) return
        withTimeoutOrNull(firstMediaWaitMs(state.value.series)) { firstMediaShown.first { shown -> shown } }
    }

    private suspend fun awaitResolutionTurn(postId: PostId) {
        fun ready(shown: Boolean, current: ViewerUiState) = shown || current.currentPage?.post?.id == postId
        if (ready(firstMediaShown.value, mutableState.value)) return
        withTimeoutOrNull(firstMediaWaitMs(state.value.series)) { combine(firstMediaShown, mutableState, ::ready).first { it } }
    }

    private fun cancelSessionJobs() {
        prefetches.cancelAll()
        resolutionJobs.values.toList().forEach(Job::cancel)
        resolutionJobs.clear()
    }

    override fun onCleared() {
        synchronized(lock) {
            cancelSessionJobs()
            effectChannel.close()
        }
    }

    companion object {
        fun factory(
            postResolver: ViewerPostResolver,
            mediaPrefetcher: ViewerMediaPrefetcher,
            playbackModeProvider: () -> ViewerPlaybackMode,
            commentsLoader: CommentsLoading = UnsupportedCommentsLoader,
            admission: MediaAdmission = MediaAdmission.shared,
            queue: ViewerQueue,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                ViewerViewModel(
                    savedStateHandle = createSavedStateHandle(),
                    postResolver = postResolver,
                    mediaPrefetcher = mediaPrefetcher,
                    playbackModeProvider = playbackModeProvider,
                    commentsLoader = commentsLoader,
                    admission = admission,
                    queue = queue,
                )
            }
        }
    }
}

internal fun viewerResolutionTimeoutMs(series: ViewerSeries?): Long =
    if (series is ViewerSeries.Watching) VIEWER_SERIES_RESOLUTION_TIMEOUT_MS else VIEWER_RESOLUTION_TIMEOUT_MS

internal fun viewerNextEpisodeLeadMs(playbackRate: Float, resolutionMs: Long): Long {
    val wallMs = VIEWER_NEXT_EPISODE_BUFFER_MS + maxOf(resolutionMs * 2, VIEWER_NEXT_EPISODE_MIN_RESOLUTION_MS) + VIEWER_PROGRESS_INTERVAL_MS
    return (wallMs * playbackRate).toLong()
}

internal const val VIEWER_NEXT_EPISODE_BUFFER_MS = 50_000L
internal const val VIEWER_NEXT_EPISODE_MIN_RESOLUTION_MS = 6_000L
internal const val VIEWER_RESOLUTION_TIMEOUT_MS = 15_000L
internal const val VIEWER_SERIES_RESOLUTION_TIMEOUT_MS = 60_000L
internal const val VIEWER_PREFETCH_READY_WAIT_MS = 1_500L
internal const val VIEWER_CHAPTER_READY_WAIT_MS = 30_000L
internal const val VIEWER_GIF_HOLD_MAX_MS = 30_000L

private class ViewerVisit(val media: ViewerMediaKey?) {
    val expired = MutableStateFlow(false)
    private var limit: Job? = null
    private var ended = false

    fun startLimit(scope: CoroutineScope) = synchronized(this) {
        if (limit == null && !ended) {
            limit = scope.launch {
                delay(VIEWER_GIF_HOLD_MAX_MS)
                expired.value = true
            }
        }
    }

    fun end() = synchronized(this) {
        ended = true
        limit?.cancel()
    }
}

internal val ViewerUiState.currentMediaSettled: Boolean
    get() = currentPage?.loadingChapterPages(series) != true &&
        (currentMedia?.ready == true || mediaError != null)

internal fun firstMediaWaitMs(series: ViewerSeries?): Long =
    if (series is ViewerSeries.Reading) VIEWER_CHAPTER_READY_WAIT_MS else VIEWER_PREFETCH_READY_WAIT_MS

internal fun ViewerSession.toViewerSessionIdentity(): ViewerSessionIdentity {
    return ViewerSessionIdentity(
        value = sessionId,
        queryHash = context.queryHash,
        streamKey = context.streamSource.name,
    )
}

internal fun ViewerSession.toReplaceViewerSessionAction(
    requiresResolution: (Post) -> Boolean = { false },
): ViewerAction.ReplaceSession {
    return ViewerAction.ReplaceSession(
        session = toViewerSessionIdentity(),
        posts = posts.toList(),
        initialPageIndex = context.startIndex,
        initialMediaIndices = initialMediaIndices,
        resolutionRequiredPostIds = resolutionRequiredPostIds(posts, requiresResolution),
        series = series,
        startsChannel = startsChannel,
    )
}

private fun ViewerSession.resolutionRequiredPostIds(
    candidates: List<Post>,
    requiresResolution: (Post) -> Boolean,
): Set<PostId> = candidates
    .asSequence()
    .filter { post -> requiresResolution(post) || requiresViewerPostResolution(post, context.streamSource) }
    .mapTo(linkedSetOf(), Post::id)
