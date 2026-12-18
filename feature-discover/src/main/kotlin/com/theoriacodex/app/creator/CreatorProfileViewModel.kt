package com.theoriacodex.app.creator

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.app.creator.state.CreatorEffect
import com.theoriacodex.app.creator.state.CreatorFailureReason
import com.theoriacodex.app.creator.state.CreatorRequestKind
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.creator.state.reduce
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.RelatedPostsDiagnostics
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.related.retainedLikedPostIds
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.app.media.reconnections
import com.theoriacodex.app.media.replacingPostSnapshot
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.app.ui.state.RouteStateOwner
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

class CreatorProfileViewModel(
    private val engine: CreatorRouteEngine,
    private val savedStateHandle: SavedStateHandle,
    coroutineScope: CoroutineScope? = null,
    relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
    reconnections: Flow<Unit> = emptyFlow(),
    relatedPostsLog: (String) -> Unit = {},
) : ViewModel(), RouteStateOwner<CreatorUiState, CreatorAction, CreatorEffect>, ViewerFeedOwner {
    constructor(
        coordinator: CreatorProfileCoordinator,
        savedStateHandle: SavedStateHandle,
        relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
        reconnections: Flow<Unit> = emptyFlow(),
        relatedPostsLog: (String) -> Unit = {},
    ) : this(
        engine = coordinator,
        savedStateHandle = savedStateHandle,
        relatedPostsLoader = relatedPostsLoader,
        reconnections = reconnections,
        relatedPostsLog = relatedPostsLog,
    )

    private val ownerScope = coroutineScope ?: viewModelScope
    private var requestJob: Job? = null
    private var detailsJob: Job? = null
    private var seenJob: Job? = null
    private var supportedAtOpen = emptySet<String>()
    private val mutableSeenAtOpen = MutableStateFlow<CreatorSeenSnapshot?>(null)

    val seenAtOpen: StateFlow<CreatorSeenSnapshot?> = mutableSeenAtOpen.asStateFlow()

    private val mutableState = MutableStateFlow(CreatorUiState())
    override val state: StateFlow<CreatorUiState> = mutableState.asStateFlow()

    private val relatedDiagnostics = RelatedPostsDiagnostics("creator", this, relatedPostsLog)
    private val relatedPosts = RelatedPostsRouteController(
        scope = ownerScope,
        loader = relatedPostsLoader,
        currentState = { mutableState.value.relatedPosts },
        canonicalPosts = { mutableState.value.results },
        promotePost = { post, index ->
            val current = mutableState.value
            mutableState.value = current.copy(
                results = current.results.toMutableList().apply { add(index.coerceIn(0, size), post) },
            )
        },
        updateState = { related ->
            relatedDiagnostics.record("state updated", related)
            mutableState.value = mutableState.value.copy(relatedPosts = related)
        },
        onClear = { state, reason -> relatedDiagnostics.record("clear: $reason", state) },
    )

    private val effectChannel = Channel<CreatorEffect>(capacity = Channel.BUFFERED)
    override val effects: Flow<CreatorEffect> = effectChannel.receiveAsFlow()
    override val streamSource = ViewerStreamSource.CREATOR_PROFILE
    override val viewerFeed: ViewerFeedSnapshot get() = mutableState.value.viewerFeed()
    override val viewerFeedChanges: Flow<ViewerFeedSnapshot> = mutableState.map { it.viewerFeed() }.distinctUntilChanged()
    override val related: RelatedPostsRouteController get() = relatedPosts
    init {
        relatedDiagnostics.record("owner created", mutableState.value.relatedPosts)
        addCloseable("related-posts-diagnostics", java.io.Closeable {
            relatedDiagnostics.record("owner cleared", mutableState.value.relatedPosts)
        })
        restoredCreator()?.let { creator -> onAction(CreatorAction.OpenCreator(creator, selected = restoredFeed())) }
        ownerScope.launch { reconnections.collect { retryAfterReconnect() } }
    }

    private suspend fun retryAfterReconnect() {
        mutableState.first { !it.isRefreshing && !it.isPaging }
        onAction(CreatorAction.Reconnected)
    }

    override fun onAction(action: CreatorAction) {
        if (action is CreatorAction.OpenCreator) openCreator(action) else reduceAction(action)
    }

    private fun openCreator(action: CreatorAction.OpenCreator) {
        val merged = action.members.size > 1
        val opened = when {
            merged -> action.copy(feeds = emptyList())
            action.feeds.isEmpty() -> action.copy(feeds = engine.accountFeeds(action.creator))
            else -> action
        }
        detailsJob?.cancel(CancellationException("Creator replaced"))
        supportedAtOpen = supportedKeys(opened.members)
        if (merged) clearSeenSnapshot() else snapshotSeen(opened.creator, opened.members)
        reduceAction(opened)
        if (opened.feeds.isNotEmpty()) launchDetails(opened.creator)
    }

    private fun clearSeenSnapshot() {
        seenJob?.cancel(CancellationException("Creator replaced"))
        mutableSeenAtOpen.value = null
    }

    private fun snapshotSeen(creator: CreatorProfile, members: List<CreatorProfile>) {
        seenJob?.cancel(CancellationException("Creator replaced"))
        mutableSeenAtOpen.value = null
        seenJob = ownerScope.launch {
            val seen = runCatchingPreservingCancellation { engine.seenMarkKeys(members) }.getOrNull() ?: return@launch
            mutableSeenAtOpen.value = CreatorSeenSnapshot(creator, seen)
        }
    }

    private fun launchDetails(creator: CreatorProfile) {
        detailsJob = ownerScope.launch {
            val details = runCatchingPreservingCancellation { engine.accountDetails(creator) }.getOrNull() ?: return@launch
            onAction(CreatorAction.DetailsLoaded(creator, details))
        }
    }

    private fun reduceAction(action: CreatorAction) {
        val previous = mutableState.value
        val transition = previous.reduce(action)
        val feedChanged = transition.state.selectedFeed != previous.selectedFeed
        if (feedChanged) requestJob?.cancel(CancellationException("Creator feed changed"))
        if (action == CreatorAction.SourceUnavailable || feedChanged ||
            (transition.effect as? CreatorEffect.LoadPage)?.request?.kind == CreatorRequestKind.REFRESH
        ) {
            relatedPosts.clear("creator refresh, feed or capability changed")
        }
        mutableState.value = transition.state.copy(relatedPosts = mutableState.value.relatedPosts)
        transition.state.creator?.let(::persistCreator)
        savedStateHandle[KEY_FEED] = transition.state.selectedFeed.name
        transition.effect?.let(::handleEffect)
    }

    fun onSourceAvailabilityChanged() {
        val current = mutableState.value
        if (current.creator == null) return
        val supported = supportedKeys(current.members)
        val changed = supported != supportedAtOpen
        supportedAtOpen = supported
        if (supported.isEmpty()) {
            onAction(CreatorAction.SourceUnavailable)
            requestJob?.cancel(CancellationException("Creator capability unavailable"))
        } else if (current.merged && changed) {
            openCreator(CreatorAction.OpenCreator(requireNotNull(current.creator), members = current.members))
        } else if (current.failureReason == CreatorFailureReason.UNSUPPORTED_SOURCE) {
            onAction(CreatorAction.Refresh)
        }
    }

    private fun supportedKeys(members: List<CreatorProfile>) =
        members.filter(engine::supports).mapTo(mutableSetOf(), CreatorProfile::followKey)

    suspend fun resolvePost(postId: PostId): Post? =
        engine.resolvePost(postId)?.also(::rememberResolvedPost)

    override fun loadNextPage() = onAction(CreatorAction.LoadNextPage)

    override fun retryPage() = onAction(CreatorAction.RetryPage)

    override fun rememberResolvedPost(post: Post) {
        val current = mutableState.value
        mutableState.value = current.copy(results = current.results.replacingPostSnapshot(post))
    }

    private fun handleEffect(effect: CreatorEffect) {
        when (effect) {
            is CreatorEffect.LoadPage -> launchRequest(effect)
            is CreatorEffect.OpenViewer, CreatorEffect.NavigateBack -> effectChannel.trySend(effect)
        }
    }

    private fun launchRequest(effect: CreatorEffect.LoadPage) {
        requestJob?.cancel(CancellationException("Creator request replaced"))
        requestJob = ownerScope.launch {
            try {
                val merged = effect.members.size > 1
                val loaded = if (merged) {
                    loadMergedCreatorPage(effect.members, effect.pageToken, engine::supports, effect.resting) { member, token ->
                        engine.load(member, AccountFeed.UPLOADS, token)
                    }
                } else MergedCreatorPage(engine.load(effect.creator, effect.feed, effect.pageToken), emptySet())
                ensureActive()
                if (mutableState.value.activeRequest != effect.request) return@launch
                onAction(CreatorAction.PageLoaded(effect.request, loaded.page, loaded.failedMembers, loaded.suppliers))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                onAction(requestFailure(effect, error))
            } finally {
                if (!isActive) onAction(CreatorAction.RequestCancelled(effect.request))
            }
        }
    }

    private fun Throwable.rootFailure() = (this as? MergedPageFailure)?.cause ?: this

    private fun requestFailure(effect: CreatorEffect.LoadPage, error: Throwable) = CreatorAction.RequestFailed(
        effect.request,
        error.message ?: if (effect.feed == AccountFeed.FAVORITES) "Could not load favorites" else "Could not load creator uploads",
        when {
            effect.members.none(engine::supports) -> CreatorFailureReason.UNSUPPORTED_SOURCE
            (error.rootFailure() as? SourceAdapterException)?.reason.let { it == SourceFailureReason.AUTH_REQUIRED || it == SourceFailureReason.AUTH_EXPIRED } ->
                CreatorFailureReason.ACCOUNT
            else -> CreatorFailureReason.REQUEST_FAILED
        },
        (error as? MergedPageFailure)?.failedMembers.orEmpty(),
    )

    private fun persistCreator(creator: CreatorProfile) {
        savedStateHandle[KEY_SOURCE] = creator.source.id
        savedStateHandle[KEY_DISPLAY_NAME] = creator.displayName
        savedStateHandle[KEY_PROFILE_ID] = creator.profileId
        savedStateHandle[KEY_PROFILE_URL] = creator.profileUrl
        savedStateHandle[KEY_UPLOADS_QUERY] = creator.uploadsQuery
    }

    private fun restoredCreator(): CreatorProfile? {
        val source = savedStateHandle.get<String>(KEY_SOURCE)
            ?.let { name -> SourceKey.parse(name) }
            ?: return null
        val displayName = savedStateHandle.get<String>(KEY_DISPLAY_NAME)
            ?.takeIf(String::isNotBlank)
            ?: return null
        return CreatorProfile(
            source = source,
            displayName = displayName,
            profileId = savedStateHandle[KEY_PROFILE_ID],
            profileUrl = savedStateHandle[KEY_PROFILE_URL],
            uploadsQuery = savedStateHandle[KEY_UPLOADS_QUERY],
        )
    }

    private fun restoredFeed(): AccountFeed? =
        savedStateHandle.get<String>(KEY_FEED)?.let { name -> AccountFeed.entries.firstOrNull { it.name == name } }

    companion object {
        fun factory(
            coordinator: CreatorProfileCoordinator,
            relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
            networkOnline: Flow<Boolean> = emptyFlow(),
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                CreatorProfileViewModel(
                    coordinator = coordinator,
                    savedStateHandle = createSavedStateHandle(),
                    relatedPostsLoader = relatedPostsLoader,
                    reconnections = networkOnline.reconnections(),
                    relatedPostsLog = RelatedPostsDiagnostics.logcat,
                )
            }
        }

        const val KEY_SOURCE = "creator_source"
        const val KEY_DISPLAY_NAME = "creator_display_name"
        const val KEY_PROFILE_ID = "creator_profile_id"
        const val KEY_PROFILE_URL = "creator_profile_url"
        const val KEY_UPLOADS_QUERY = "creator_uploads_query"
        const val KEY_FEED = "creator_feed"
    }
}

private fun CreatorUiState.viewerFeed() = ViewerFeedSnapshot(
    queryHash = queryHash,
    results = results,
    canLoadMore = canLoadMore,
    loadingMore = isPaging,
    pageFailed = !isPaging && canLoadMore && errorMessage != null,
    retainedLikedPostIds = relatedPosts.retainedLikedPostIds,
    relatedPosts = relatedPosts,
)
