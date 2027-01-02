package com.theoriacodex.app.ui

import kotlinx.coroutines.sync.Mutex
import com.theoriacodex.app.triage.leftUnfiledAfterSwipes
import com.theoriacodex.app.codex.unfiledOffer
import com.theoriacodex.app.codex.codexCleaningCopies
import com.theoriacodex.app.codex.codexCleaningReviewPosts
import com.theoriacodex.app.media.MediaDurationKey
import com.theoriacodex.app.media.MediaDurationState
import com.theoriacodex.app.media.animatedDurationMs
import com.theoriacodex.app.media.isAnimatedPost
import com.theoriacodex.app.media.mediaDurationKey
import com.theoriacodex.app.recommend.trainingTagsFor
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.under
import com.theoriacodex.app.triage.HideRules
import com.theoriacodex.app.triage.HideTarget
import com.theoriacodex.app.triage.TriageActions
import com.theoriacodex.app.triage.TriageFeed
import com.theoriacodex.app.triage.TriageFeedSnapshot
import com.theoriacodex.app.triage.TriageRemoval
import com.theoriacodex.app.triage.TriageReversal
import com.theoriacodex.app.triage.hideRules
import com.theoriacodex.app.triage.settled
import com.theoriacodex.app.ui.navigation.TriageMode
import com.theoriacodex.app.ui.navigation.TriageRequest
import com.theoriacodex.app.ui.navigation.TriageSeed
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext

internal class SeededTriageFeed(
    override val snapshots: Flow<TriageFeedSnapshot>,
    val candidates: Flow<List<Post>>,
    override val ofCreator: Boolean = false,
    private val nextPage: () -> Unit,
    private val retry: () -> Unit = {},
) : TriageFeed {
    override fun loadNextPage() = nextPage()
    override fun retryPage() = retry()
}

internal fun TheoriaShell.triageFeed(request: TriageRequest, seed: TriageSeed, search: SearchScope): SeededTriageFeed? = when (request.source) {
    ViewerStreamSource.SEARCH, ViewerStreamSource.CREATOR_PROFILE ->
        routes.feed(request.source, search)?.takeIf { it.viewerFeed.queryHash == request.feedKey }
            ?.seededTriageFeed(request.feedKey, seed, request.source == ViewerStreamSource.CREATOR_PROFILE, features.mediaDurationCoordinator.states)
    ViewerStreamSource.CODEX -> request.codexId?.let { codexId ->
        val alsoIn = (request.mode as? TriageMode.RemoveFromCodex)?.alsoIn.orEmpty()
        val snapshots = if (alsoIn.isEmpty()) flowOf(TriageFeedSnapshot(seed.posts, canLoadMore = false))
        else cleaningReviewSnapshots(codexId, alsoIn)
        SeededTriageFeed(snapshots, flowOf(emptyList()), nextPage = {})
    }
    ViewerStreamSource.FOR_YOU, ViewerStreamSource.RELATED, ViewerStreamSource.RECENTS, ViewerStreamSource.TRAIL,
    ViewerStreamSource.SERIES -> null
}

internal fun TheoriaShell.triageRemoval(request: TriageRequest): TriageRemoval? {
    val codexId = request.codexId?.takeIf { request.mode is TriageMode.RemoveFromCodex } ?: return null
    val commands = owners.codexCommands
    return TriageRemoval { post -> commands.removeWithOwnUndo(codexId, post) }
}

internal suspend fun TheoriaShell.settledTriage(request: TriageRequest, seed: TriageSeed, marksTurn: Mutex): Pair<TriageRequest, TriageSeed> {
    if (seed.leavesSkippedUnfiled) return request to seed.offeringUnfiled(request, leftUnfiledAfterSwipes(marksTurn, data.uiRestoreRepository))
    val search = currentSearch.current?.takeIf { request.source == ViewerStreamSource.SEARCH } ?: return request to seed
    search.onAction(SearchAction.SettleSearch)
    val query = search.state.first { state -> !state.loading }.query
    val settled = request.copy(feedKey = query.appliedQueryHash.ifBlank { request.feedKey })
    val sameQuery = settled == request
    val dates = if (sameQuery) seed.filters.dateRange else query.applied.dateRange?.boundsAt(System.currentTimeMillis())
    return settled to seed.settled(sameQuery, dates)
}

private fun TriageSeed.offeringUnfiled(request: TriageRequest, left: Set<String>): TriageSeed =
    copy(posts = unfiledOffer(posts, requireNotNull(request.codexId), left))

internal fun ViewerFeedOwner.seededTriageFeed(
    queryHash: String,
    seed: TriageSeed,
    ofCreator: Boolean,
    lengths: Flow<Map<MediaDurationKey, MediaDurationState>>,
): SeededTriageFeed {
    val owner = this
    val feed: Flow<ViewerFeedSnapshot?> = owner.viewerFeedChanges.onStart { emit(owner.viewerFeed) }.transformWhile { feed ->
        val same = feed.queryHash == queryHash
        emit(feed.takeIf { same })
        same
    }
    val snapshots = combine(feed, if (seed.lengthFilterActive) lengths else flowOf(emptyMap())) { current, decided ->
        if (current == null) return@combine TriageFeedSnapshot(emptyList(), canLoadMore = false)
        val posts = current.cards.under(seed.filters)
        val shown = seed.filter(posts, decidedLengths(posts, decided))
        TriageFeedSnapshot(
            seed.posts + shown, current.canLoadMore, loaded = current.loadGeneration.toInt(),
            loadingMore = current.loadingMore, pageFailed = current.pageFailed,
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
    return SeededTriageFeed(
        snapshots,
        feed.map { current -> current?.cards?.under(seed.filters).orEmpty() },
        ofCreator,
        nextPage = { if (owner.viewerFeed.queryHash == queryHash) owner.loadNextPage() },
        retry = { if (owner.viewerFeed.queryHash == queryHash) owner.retryPage() },
    )
}

private fun TheoriaShell.cleaningReviewSnapshots(codexId: String, alsoIn: Set<String>): Flow<TriageFeedSnapshot> = flow {
    val codices = data.codexRepository
    val posts = codices.observeCodexPosts(codexId, CodexSortMode.NEWEST_SAVED).first()
    val comparisons = alsoIn.map { codices.observeCodexItems(it).first() }
    val copies = codexCleaningCopies(features.pictureLikeness, codexId, alsoIn).values.flatten().toSet()
    emit(TriageFeedSnapshot(codexCleaningReviewPosts(posts, comparisons, copies), canLoadMore = false))
}

private fun decidedLengths(posts: List<Post>, decided: Map<MediaDurationKey, MediaDurationState>): Map<PostId, Long> =
    if (decided.isEmpty()) emptyMap() else buildMap {
        posts.forEach { post ->
            if (!isAnimatedPost(post) || animatedDurationMs(post) != null) return@forEach
            (decided[mediaDurationKey(post)] as? MediaDurationState.Known)?.let { known -> put(post.id, known.durationMs) }
        }
    }

internal class ShellTriageActions(private val shell: TheoriaShell) : TriageActions {
    private val settings get() = shell.data.settingsRepository
    private val likes get() = shell.workflows.likesCodexSync
    private val activeProfile get() = shell.owners.settings.state.value.activeProfile

    override val hidden: Flow<HideRules> = settings.observeSettings().map(AppSettings::hideRules).distinctUntilChanged()

    override suspend fun like(post: Post): TriageReversal? = like(activeProfile, post)

    override suspend fun hide(target: HideTarget): TriageReversal? = hide(activeProfile.profileId, target)

    override fun atDecision(): TriageActions {
        val profile = activeProfile
        val actions = this
        return object : TriageActions by actions {
            override suspend fun like(post: Post) = actions.like(profile, post)
            override suspend fun hide(target: HideTarget) = actions.hide(profile.profileId, target)
        }
    }

    private suspend fun like(profile: RecommendationProfile, post: Post): TriageReversal? {
        val tags = withContext(Dispatchers.Default) { trainingTagsFor(post) }
        val like = likes.likeIfAbsent(profile, post, tags) ?: return null
        return { likes.removeLike(profile, post, like) }
    }

    private suspend fun hide(profileId: String, target: HideTarget): TriageReversal? = when (target) {
        is HideTarget.Tag -> {
            val tags = listOf(target.tag)
            if (!settings.addForYouBlacklistEntry(profileId, target.source, tags)) null
            else suspend { settings.removeForYouBlacklistEntry(profileId, target.source, tags) }
        }
        is HideTarget.Creator -> {
            val creators = listOf(target.creator)
            if (!settings.hideCreators(profileId, creators)) null else suspend { settings.unhideCreators(profileId, creators) }
        }
    }
}
