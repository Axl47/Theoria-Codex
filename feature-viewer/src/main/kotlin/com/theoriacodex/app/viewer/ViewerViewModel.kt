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
import com.theoriacodex.app.ui.state.AppRouteSavedStateKeys
import com.theoriacodex.app.ui.state.RouteStateOwner
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerEffect
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.domain.model.ViewerPlaybackMode
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchRequest
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.ViewerQueueEntry
import com.theoriacodex.app.viewer.state.queueOwner
import com.theoriacodex.app.viewer.state.ViewerReduction
import com.theoriacodex.app.viewer.state.ViewerSourceFacts
import com.theoriacodex.app.viewer.state.reduceViewerState
import com.theoriacodex.app.viewer.state.viewerChannelNowMs
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.coroutines.launchRecorded
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.app.media.admission.AdmissionConsumer
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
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

fun interface ViewerMediaPrefetcher {
    suspend fun prefetch(
        session: ViewerSessionIdentity,
        media: ViewerMediaState,
        request: ViewerPrefetchRequest,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit,
    ): ViewerPrefetchResult
}

class ViewerViewModel(
    private val savedStateHandle: SavedStateHandle,
    private val postResolver: ViewerPostResolver,
    private val mediaPrefetcher: ViewerMediaPrefetcher,
    private val playbackModeProvider: () -> ViewerPlaybackMode,
    scopeOverride: CoroutineScope? = null,
    commentsLoader: CommentsLoading = UnsupportedCommentsLoader,
    private val admission: MediaAdmission = MediaAdmission.shared,
    private val queue: ViewerQueue = ViewerQueue(),
) : ViewModel(), RouteStateOwner<ViewerUiState, ViewerAction, ViewerEffect.Route> {
    private val lock = Any()
    private val workScope = scopeOverride ?: viewModelScope
    private val effectChannel = Channel<ViewerEffect.Route>(capacity = Channel.BUFFERED)
    private val sessionJobs = mutableMapOf<ViewerWorkKey, Job>()
    private val recordedVisiblePosts = mutableSetOf<PostId>()
    private val prefetchConsumers = mutableMapOf<ViewerPrefetchTarget, AdmissionConsumer>()
    private val spoolRoles = mutableMapOf<ViewerPrefetchTarget, MutableStateFlow<AdmissionRole>>()
    private var desiredPrefetchTargets = emptySet<ViewerPrefetchTarget>()
    private val downloadingSpools = mutableMapOf<ViewerMediaKey, Job>()
    private val prefetchLedger = ViewerPrefetchLedger()
    private val firstMediaShown = MutableStateFlow(false)
    private var lastCurrentPostId: PostId? = null

    private val mutableState = MutableStateFlow(restoredViewerState(savedStateHandle))
    override val state: StateFlow<ViewerUiState> = mutableState.asStateFlow()
    override val effects: Flow<ViewerEffect.Route> = effectChannel.receiveAsFlow()
    private val mutableSession = MutableStateFlow<ViewerSession?>(null)
    @Volatile private var reportingSession: ViewerSession? = null
    @Volatile private var watchedThrough: PostId? = null
    @Volatile private var lastResolutionMs = 0L
    private val visit = MutableStateFlow(ViewerVisit(mutableState.value.currentMedia?.key))
    val session: StateFlow<ViewerSession?> = mutableSession.asStateFlow()

    val comments = PostCommentsController(commentsLoader, workScope, beforeFirstFetch = ::awaitFirstMediaShown)

    suspend fun followQueue() {
        queue.entries.collect { entries -> onAction(queueChanged(entries)) }
    }

    private fun queueChanged(entries: List<ViewerQueueEntry>) = ViewerAction.QueueChanged(
        entries, mutableSession.value?.resolutionRequiredPostIds(entries.map { it.post }, ::requiresResolution).orEmpty(),
    )

    val pendingRestoration: ViewerSessionIdentity?
        get() = state.value.takeIf { current -> current.pages.isEmpty() }?.session

    val restorationRequest: ViewerRestorationRequest?
        get() = pendingRestoration?.let { identity ->
            ViewerRestorationRequest(
                session = identity,
                selectedPostId = decodeViewerPostId(savedStateHandle[ViewerSavedStateKeys.SELECTED_POST]),
                orderedPostIds = savedStateHandle.get<ArrayList<String>>(ViewerSavedStateKeys.ORDERED_POSTS)
                    .orEmpty().mapNotNull(::decodeViewerPostId),
                selectedMediaIndex = savedStateHandle[ViewerSavedStateKeys.MEDIA_INDEX] ?: 0,
                recentsSection = savedStateHandle.get<String>(ViewerSavedStateKeys.RECENTS_SECTION)?.let { encoded ->
                    com.theoriacodex.data.repository.RecentPostSection.entries.firstOrNull { it.name == encoded }
                },
                selectedPositionMs = savedStateHandle.get<Long>(ViewerSavedStateKeys.POSITION_MS)?.takeIf {
                    savedStateHandle.get<String>(ViewerSavedStateKeys.POSITION_POST) == savedStateHandle.get<String>(ViewerSavedStateKeys.SELECTED_POST) &&
                        savedStateHandle.get<String>(ViewerSavedStateKeys.POSITION_SESSION) == identity.value
                },
            )
        }

    override fun onAction(action: ViewerAction) {
        if (action is ViewerAction.QueuePrefetch) {
            queuePrefetch(action.requests)
            return
        }
        if (action is ViewerAction.RequestPageResolution && !mayResolve(action.postId)) return
        var before = ViewerUiState.Empty
        var consumed = emptySet<Long>()
        val reduction = synchronized(lock) {
            if (action is ViewerAction.ReplaceSession) resetSessionWork(action)
            val nowMs = viewerChannelNowMs()
            before = mutableState.value
            val reduced = reduceViewerState(before, action, nowMs)
            val shared = if (action is ViewerAction.ReplaceSession) queue.entries.value else emptyList()
            val result = if (action is ViewerAction.ReplaceSession) replacedSession(before, reduced, action, shared, nowMs) else reduced
            val offered = before.queue.entries + (action as? ViewerAction.QueueChanged)?.entries.orEmpty() + shared
            consumed = offered.mapTo(mutableSetOf()) { it.id } - result.state.queue.entries.mapTo(mutableSetOf()) { it.id }
            result.also {
                mutableState.value = result.state
                noteVisit(result.state)
                persist(result.state)
                noteFirstMediaShown(result.state)
            }
        }
        consumed.forEach(queue::consume)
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
        return reduceViewerState(started.state, queueChanged(shared), nowMs)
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

    fun appendSessionPosts(session: ViewerSession, basis: List<ViewerPageState>, posts: List<Post>) {
        val current = mutableSession.value ?: return
        if (current.sessionId != session.sessionId) return
        val pages = state.value.pages
        val added = if (pages === basis) posts else newViewerPosts(pages.map { it.post }, posts)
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
            val replaced = sessionJobs.keys.filterIsInstance<ViewerWorkKey.Prefetch>().filter { it.target.key.postId == post.id }
            desiredPrefetchTargets -= replaced.map(ViewerWorkKey.Prefetch::target).toSet()
            admission.batch { replaced.forEach(::cancelPrefetch) }
            if (recovered) sessionJobs.remove(ViewerWorkKey.Resolution(post.id))?.cancel()
            prefetchLedger.forget(post.id)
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
        if (current.currentPage?.post?.id == post.id) current.session?.let { savePosition(it, post.id, progress.positionMs) }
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
            mutableState.value = if (retainPresentation) ViewerUiState(
                series = current.series,
                pages = current.pages,
                currentPageIndex = current.currentPageIndex,
                controls = current.controls.copy(
                    chromeVisible = false,
                    panel = null,
                    slideshow = false,
                    playback = current.controls.playback.copy(playing = false),
                ),
                visit = current.visit,
                blockers = current.blockers,
            ) else ViewerUiState.Empty.copy(visit = current.visit, blockers = current.blockers)
            noteVisit(mutableState.value)
            clearSavedState()
        }
    }

    private fun handleEffect(effect: ViewerEffect) {
        if (effect.session != state.value.session) return
        when (effect) {
            is ViewerEffect.ResolvePost -> launchResolution(effect)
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
            sessionJobs.keys.filterIsInstance<ViewerWorkKey.Resolution>().filter { it.postId !in desired && it.postId !in collectingLateServers }
                .onEach { sessionJobs.remove(it)?.cancel() }
        }
        obsolete.forEach { key -> onAction(ViewerAction.ResolutionCancelled(session, key.postId)) }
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
        launchSessionJob(ViewerWorkKey.Resolution(effect.postId)) {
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

    private fun launchPrefetch(
        session: ViewerSessionIdentity,
        request: ViewerPrefetchRequest,
        media: ViewerMediaState,
    ) {
        val key = ViewerWorkKey.Prefetch(request.target)
        if (media.kind != ViewerMediaKind.GIF && prefetchLedger.isDownloaded(request.target)) {
            launchSessionJob(key, undispatched = true) {
                awaitFirstMediaShown()
                runPrefetch(session, request, media, MutableStateFlow(request.role))
            }
            return
        }
        if (media.kind == ViewerMediaKind.GIF || media.kind == ViewerMediaKind.UGOIRA) {
            val role = MutableStateFlow(request.role)
            spoolRoles[request.target] = role
            launchSessionJob(key, undispatched = true) {
                if (media.kind == ViewerMediaKind.GIF) {
                    awaitCurrentSettled()
                    runSpoolPrefetch(session, request, media, role, ::awaitCurrentSettled)
                } else {
                    awaitFirstMediaShown()
                    runSpoolPrefetch(session, request, media, role)
                }
            }.invokeOnCompletion {
                synchronized(lock) { spoolRoles.remove(request.target, role) }
            }
            return
        }
        val transfer = admission.transfer()
        val consumer = transfer.join(request.role)
        prefetchConsumers[request.target] = consumer
        launchSessionJob(key, undispatched = true) {
            awaitFirstMediaShown()
            transfer.withTurn { runPrefetch(session, request, media, MutableStateFlow(request.role)) }
        }.invokeOnCompletion {
            consumer.close()
            synchronized(lock) { prefetchConsumers.remove(request.target, consumer) }
        }
    }

    private fun cancelPrefetch(key: ViewerWorkKey.Prefetch) {
        prefetchConsumers.remove(key.target)?.close()
        spoolRoles -= key.target
        sessionJobs.remove(key)?.cancel()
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

    private suspend fun runSpoolPrefetch(
        session: ViewerSessionIdentity,
        request: ViewerPrefetchRequest,
        media: ViewerMediaState,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit = {},
    ) {
        val job = currentCoroutineContext().job
        synchronized(lock) { downloadingSpools[request.key] = job }
        try {
            runPrefetch(session, request, media, role, hold)
        } finally {
            synchronized(lock) { downloadingSpools.remove(request.key, job) }
        }
    }

    private suspend fun runPrefetch(
        session: ViewerSessionIdentity,
        request: ViewerPrefetchRequest,
        media: ViewerMediaState,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit = {},
    ) {
        currentCoroutineContext().ensureActive()
        synchronized(lock) {
            if (request.target !in desiredPrefetchTargets) throw CancellationException("Prefetch superseded")
        }
        val result = runCatchingPreservingCancellation {
            mediaPrefetcher.prefetch(session, media, request, role, hold).also { currentCoroutineContext().ensureActive() }
        }.getOrElse {
            ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
        }
        synchronized(lock) {
            if (state.value.session == session) prefetchLedger.record(request.target, result)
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

    private fun queuePrefetch(requests: List<ViewerPrefetchRequest>) {
        synchronized(lock) {
            val current = state.value
            val session = current.session ?: return
            fun mediaFor(key: ViewerMediaKey) = current.pages.firstOrNull { page -> page.post.id == key.postId }
                ?.media?.getOrNull(key.mediaIndex)?.takeIf { media -> media.key == key }
            val wanted = requests.asSequence()
                .filterNot(prefetchLedger::isDone)
                .distinctBy(ViewerPrefetchRequest::key)
                .mapNotNull { request -> mediaFor(request.key)?.let { media -> request to media } }
                .toList()
            val wantedTargets = wanted.map { (request, _) -> request.target }.toSet()
            val downloadingKeys = downloadingSpools.filter { (key, job) -> key == current.currentMedia?.key && job.isActive }.keys
            val prefetches = sessionJobs.keys.filterIsInstance<ViewerWorkKey.Prefetch>()
            desiredPrefetchTargets = wantedTargets + prefetches.map(ViewerWorkKey.Prefetch::target).filter { target -> target.key in downloadingKeys }
            val roles = wanted.associate { (request, _) -> request.target to request.role }
            admission.batch {
                prefetches.filterNot { key -> key.target in desiredPrefetchTargets }.forEach(::cancelPrefetch)
                prefetchConsumers.forEach { (target, consumer) -> consumer.role = roles[target] ?: AdmissionRole.ACTIVE }
                spoolRoles.forEach { (target, role) -> role.value = roles[target] ?: AdmissionRole.ACTIVE }
                wanted.sortedByDescending { (request, _) -> request.role }.forEach { (request, media) ->
                    if (ViewerWorkKey.Prefetch(request.target) !in sessionJobs) launchPrefetch(session, request, media)
                }
            }
        }
    }

    private fun launchSessionJob(
        key: ViewerWorkKey,
        undispatched: Boolean = false,
        block: suspend CoroutineScope.() -> Unit,
    ): Job =
        synchronized(lock) {
            workScope.launchRecorded(
                record = { job ->
                    sessionJobs.put(key, job)?.cancel()
                    job.invokeOnCompletion { synchronized(lock) { sessionJobs.remove(key, job) } }
                },
                undispatched = undispatched,
                block = block,
            )
        }

    private fun cancelSessionJobs() {
        desiredPrefetchTargets = emptySet()
        prefetchLedger.clear()
        prefetchConsumers.values.toList().forEach(AdmissionConsumer::close)
        prefetchConsumers.clear()
        spoolRoles.clear()
        sessionJobs.values.toList().forEach(Job::cancel)
        sessionJobs.clear()
    }

    private fun persist(rendered: ViewerUiState) {
        val current = rendered.forOriginalNavigation()
        val session = current.session ?: run {
            clearSavedState()
            return
        }
        saveIfChanged(AppRouteSavedStateKeys.VIEWER_SESSION_ID, session.value)
        saveIfChanged(ViewerSavedStateKeys.QUERY_HASH, session.queryHash)
        saveIfChanged(ViewerSavedStateKeys.STREAM_KEY, session.streamKey)
        val mediaIndex = current.currentPage?.targetMediaIndex ?: 0
        saveIfChanged(ViewerSavedStateKeys.MEDIA_INDEX, mediaIndex)
        current.currentPage?.let { page ->
            saveIfChanged(ViewerSavedStateKeys.SELECTED_POST, encodeViewerPostId(page.post.id))
            val positionSaved = savedStateHandle.get<String>(ViewerSavedStateKeys.POSITION_POST) == encodeViewerPostId(page.post.id) &&
                savedStateHandle.get<String>(ViewerSavedStateKeys.POSITION_SESSION) == session.value
            if (!positionSaved) {
                (current.series as? ViewerSeries.Watching)?.startPositionsMs?.get(page.post.id)
                    ?.let { savePosition(session, page.post.id, it) } ?: clearSavedPosition()
            }
            saveIfChanged(
                ViewerSavedStateKeys.ORDERED_POSTS,
                ArrayList(viewerRestorationWindow(current.pages, current.currentPageIndex)
                    .map { encodeViewerPostId(it.post.id) }),
            )
            saveIfChanged(ViewerSavedStateKeys.RECENTS_SECTION, mutableSession.value?.context?.recentsSection?.name)
        }
    }

    private fun savePosition(session: ViewerSessionIdentity, postId: PostId, positionMs: Long) {
        saveIfChanged(ViewerSavedStateKeys.POSITION_SESSION, session.value)
        saveIfChanged(ViewerSavedStateKeys.POSITION_POST, encodeViewerPostId(postId))
        saveIfChanged(ViewerSavedStateKeys.POSITION_MS, positionMs)
    }

    private fun clearSavedPosition() {
        savedStateHandle.remove<String>(ViewerSavedStateKeys.POSITION_SESSION)
        savedStateHandle.remove<String>(ViewerSavedStateKeys.POSITION_POST)
        savedStateHandle.remove<Long>(ViewerSavedStateKeys.POSITION_MS)
    }

    private fun <T> saveIfChanged(key: String, value: T) {
        if (!savedStateHandle.contains(key) || savedStateHandle.get<T>(key) != value) {
            savedStateHandle[key] = value
        }
    }

    private fun clearSavedState() {
        savedStateHandle.remove<String>(AppRouteSavedStateKeys.VIEWER_SESSION_ID)
        savedStateHandle.remove<String>(ViewerSavedStateKeys.QUERY_HASH)
        savedStateHandle.remove<String>(ViewerSavedStateKeys.STREAM_KEY)
        savedStateHandle.remove<Int>(ViewerSavedStateKeys.MEDIA_INDEX)
        savedStateHandle.remove<String>(ViewerSavedStateKeys.SELECTED_POST)
        savedStateHandle.remove<ArrayList<String>>(ViewerSavedStateKeys.ORDERED_POSTS)
        savedStateHandle.remove<String>(ViewerSavedStateKeys.RECENTS_SECTION)
        clearSavedPosition()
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

    private sealed interface ViewerWorkKey {
        data class Resolution(val postId: PostId) : ViewerWorkKey
        data class Prefetch(val target: ViewerPrefetchTarget) : ViewerWorkKey
    }
}

private data class ViewerPrefetchTarget(val key: ViewerMediaKey, val streamLabel: String?)

private val ViewerPrefetchRequest.target get() = ViewerPrefetchTarget(key, streamLabel)

private val ViewerPrefetchRequest.role: AdmissionRole get() = when {
    distance <= 0 -> AdmissionRole.ACTIVE
    distance <= VIEWER_NEXT_SWIPE_DISTANCE -> AdmissionRole.NEXT_SWIPE
    else -> AdmissionRole.DISTANT_PREFETCH
}

private class ViewerPrefetchLedger {
    private val downloaded = mutableSetOf<ViewerPrefetchTarget>()
    private val decoded = mutableSetOf<ViewerPrefetchTarget>()
    private val settled = mutableSetOf<ViewerPrefetchTarget>()

    fun isDownloaded(target: ViewerPrefetchTarget) = target in downloaded

    fun isDone(request: ViewerPrefetchRequest) = request.target.let { target ->
        target in settled || (target in downloaded && !(request.decode && target !in decoded))
    }

    fun record(key: ViewerPrefetchTarget, result: ViewerPrefetchResult) {
        when (result.outcome) {
            ViewerPrefetchOutcome.WARMED -> downloaded += key
            ViewerPrefetchOutcome.SKIPPED, ViewerPrefetchOutcome.FAILED -> settled += key
        }
        if (result.decoded) decoded += key
    }

    fun forget(postId: PostId) {
        listOf(downloaded, decoded, settled).forEach { keys -> keys.removeAll { target -> target.key.postId == postId } }
    }

    fun clear() {
        listOf(downloaded, decoded, settled).forEach(MutableSet<ViewerPrefetchTarget>::clear)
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
internal const val VIEWER_NEXT_SWIPE_DISTANCE = 1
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

private val ViewerUiState.currentMediaSettled: Boolean
    get() = !(series is ViewerSeries.Reading && currentPage?.loadingGalleryMedia() == true) &&
        (currentMedia?.ready == true || mediaError != null)

internal fun firstMediaWaitMs(series: ViewerSeries?): Long =
    if (series is ViewerSeries.Reading) VIEWER_CHAPTER_READY_WAIT_MS else VIEWER_PREFETCH_READY_WAIT_MS

internal object ViewerSavedStateKeys {
    const val QUERY_HASH = "viewer_query_hash"
    const val STREAM_KEY = "viewer_stream_key"
    const val MEDIA_INDEX = "viewer_media_index"
    const val SELECTED_POST = "viewer_selected_post"
    const val ORDERED_POSTS = "viewer_ordered_posts"
    const val RECENTS_SECTION = "viewer_recents_section"
    const val POSITION_SESSION = "viewer_position_session"
    const val POSITION_POST = "viewer_position_post"
    const val POSITION_MS = "viewer_position_ms"
}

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

private fun restoredViewerState(savedStateHandle: SavedStateHandle): ViewerUiState {
    val sessionId = savedStateHandle.get<String>(AppRouteSavedStateKeys.VIEWER_SESSION_ID)
        ?.takeIf(String::isNotBlank)
        ?: return ViewerUiState.Empty
    return ViewerUiState(
        session = ViewerSessionIdentity(
            value = sessionId,
            queryHash = savedStateHandle[ViewerSavedStateKeys.QUERY_HASH],
            streamKey = savedStateHandle[ViewerSavedStateKeys.STREAM_KEY],
        ),
    )
}
