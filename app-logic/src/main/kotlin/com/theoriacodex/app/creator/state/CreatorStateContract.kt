package com.theoriacodex.app.creator.state

import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.relatedViewerContext
import com.theoriacodex.app.related.requestOrNull
import com.theoriacodex.app.creator.mergeGroupPosts
import com.theoriacodex.app.creator.membersBelowFloor
import com.theoriacodex.app.creator.releaseByDate
import com.theoriacodex.app.creator.withSuppliers
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.model.AccountDetails
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.app.creator.MemberCursor
import com.theoriacodex.app.creator.decodeMemberCursors
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

enum class CreatorEmptyReason { NO_CREATOR, UNSUPPORTED_SOURCE, NO_RESULTS }
enum class CreatorFailureReason {
    UNSUPPORTED_SOURCE,
    ACCOUNT,
    REQUEST_FAILED;

    val retriesOnReconnect: Boolean get() = this == REQUEST_FAILED
}
enum class CreatorRequestKind { REFRESH, PAGE }

data class CreatorRequestIdentity(
    val generation: Long,
    val kind: CreatorRequestKind,
    val queryHash: String,
) {
    init {
        require(generation > 0L) { "Creator request generation must be positive" }
        require(queryHash.isNotBlank()) { "Creator request query hash must not be blank" }
    }
}

data class CreatorFeedState(
    val cards: FeedCards = FeedCards(),
    val nextPageToken: String? = null,
    val errorMessage: String? = null,
    val failureReason: CreatorFailureReason? = null,
    val failedRequest: CreatorRequestKind? = null,
    val emptyReason: CreatorEmptyReason? = null,
) {
    val needsLoad: Boolean get() = cards.posts.isEmpty() && emptyReason == null && errorMessage == null

    fun withoutFailure(): CreatorFeedState = copy(errorMessage = null, failureReason = null, failedRequest = null)
}

data class CreatorUiState(
    val creator: CreatorProfile? = null,
    val members: List<CreatorProfile> = emptyList(),
    val failedMembers: Set<String> = emptySet(),
    val suppliers: Map<PostId, Set<String>> = emptyMap(),
    val heldPosts: List<Post> = emptyList(),
    val feeds: List<AccountFeed> = emptyList(),
    val selectedFeed: AccountFeed = AccountFeed.UPLOADS,
    val feedStates: Map<AccountFeed, CreatorFeedState> = emptyMap(),
    val details: AccountDetails? = null,
    val nextRequestGeneration: Long = 1L,
    val activeRequest: CreatorRequestIdentity? = null,
    val relatedPosts: RelatedPostsUiState = RelatedPostsUiState.Idle,
) {
    val feed: CreatorFeedState get() = stateOf(selectedFeed)

    val queryHash: String? get() = creator?.let { queryHashFor(it, selectedFeed) }

    val cards: FeedCards get() = feed.cards

    val nextPageToken: String? get() = feed.nextPageToken

    val errorMessage: String? get() = feed.errorMessage

    val failureReason: CreatorFailureReason? get() = feed.failureReason

    val emptyReason: CreatorEmptyReason? get() = if (creator == null) CreatorEmptyReason.NO_CREATOR else feed.emptyReason

    val isRefreshing: Boolean get() = activeRequest?.kind == CreatorRequestKind.REFRESH

    val isPaging: Boolean get() = activeRequest?.kind == CreatorRequestKind.PAGE

    val results: List<Post> get() = cards.posts

    val canLoadMore: Boolean get() = !isRefreshing && !nextPageToken.isNullOrBlank()

    val merged: Boolean get() = members.size > 1

    val tabs: List<AccountFeed>
        get() = feeds.filter { it != AccountFeed.FAVORITES || details?.favoriteCount != 0 }

    val uploads: List<Post>
        get() = stateOf(AccountFeed.UPLOADS).cards.listed

    val uploadsRefreshing: Boolean
        get() = if (selectedFeed == AccountFeed.UPLOADS) isRefreshing else stateOf(AccountFeed.UPLOADS).needsLoad

    fun updatingFeed(change: (CreatorFeedState) -> CreatorFeedState): CreatorUiState =
        copy(feedStates = feedStates + (selectedFeed to change(feed)))

    private fun stateOf(feed: AccountFeed): CreatorFeedState = feedStates[feed] ?: CreatorFeedState()
}

sealed interface CreatorAction {
    data class OpenCreator(
        val creator: CreatorProfile,
        val feeds: List<AccountFeed> = emptyList(),
        val members: List<CreatorProfile> = listOf(creator),
        val selected: AccountFeed? = null,
    ) : CreatorAction
    data class SelectFeed(val feed: AccountFeed) : CreatorAction
    data class DetailsLoaded(val creator: CreatorProfile, val details: AccountDetails) : CreatorAction
    data object Refresh : CreatorAction
    data object LoadNextPage : CreatorAction
    data object RetryPage : CreatorAction
    data object SourceUnavailable : CreatorAction
    data object Reconnected : CreatorAction
    data class OpenResult(
        val index: Int,
        val scrollOffsetHint: Int = 0,
        val visibleResults: List<Post>? = null,
        val visibilityFilters: SearchVisibilityFilters = SearchVisibilityFilters(),
    ) : CreatorAction
    data class OpenRelatedResult(val index: Int, val visibleResults: List<Post>) : CreatorAction
    data object Back : CreatorAction
    data class PageLoaded(
        val request: CreatorRequestIdentity,
        val page: Page<Post>,
        val failedMembers: Set<String> = emptySet(),
        val suppliers: Map<PostId, Set<String>> = emptyMap(),
    ) : CreatorAction
    data class RequestFailed(
        val request: CreatorRequestIdentity,
        val message: String,
        val reason: CreatorFailureReason = CreatorFailureReason.REQUEST_FAILED,
        val failedMembers: Set<String> = emptySet(),
    ) : CreatorAction
    data class RequestCancelled(val request: CreatorRequestIdentity) : CreatorAction
}

sealed interface CreatorEffect {
    data class LoadPage(
        val request: CreatorRequestIdentity,
        val creator: CreatorProfile,
        val pageToken: String?,
        val feed: AccountFeed = AccountFeed.UPLOADS,
        val members: List<CreatorProfile> = listOf(creator),
        val resting: Set<String> = emptySet(),
    ) : CreatorEffect
    data class OpenViewer(
        val posts: List<Post>,
        val context: ViewerLaunchContext,
        val visibilityFilters: SearchVisibilityFilters = SearchVisibilityFilters(),
        val liveSearchBinding: Boolean = true,
    ) : CreatorEffect
    data object NavigateBack : CreatorEffect
}

data class CreatorTransition(val state: CreatorUiState, val effect: CreatorEffect? = null)

fun CreatorUiState.reduce(action: CreatorAction): CreatorTransition = when (action) {
    is CreatorAction.OpenCreator -> openCreator(action)
    is CreatorAction.SelectFeed -> selectFeed(action.feed)
    is CreatorAction.DetailsLoaded -> detailsLoaded(action)
    CreatorAction.Refresh -> if (creator == null || isRefreshing) {
        unchanged()
    } else {
        beginRequest(CreatorRequestKind.REFRESH)
    }
    CreatorAction.LoadNextPage -> if (errorMessage != null) unchanged() else nextPage()
    CreatorAction.RetryPage -> if (feed.failedRequest == CreatorRequestKind.REFRESH) reduce(CreatorAction.Refresh) else nextPage()
    CreatorAction.Reconnected -> reconnected()
    CreatorAction.SourceUnavailable -> sourceUnavailable()
    is CreatorAction.OpenResult -> openResult(action)
    is CreatorAction.OpenRelatedResult -> openRelatedResult(action)
    CreatorAction.Back -> CreatorTransition(this, CreatorEffect.NavigateBack)
    is CreatorAction.PageLoaded -> pageLoaded(action)
    is CreatorAction.RequestFailed -> {
        if (activeRequest != action.request) unchanged() else CreatorTransition(
            failed(action.message, action.reason, action.request.kind, action.failedMembers)
        )
    }
    is CreatorAction.RequestCancelled -> cancelled(action)
}

private fun CreatorUiState.sourceUnavailable() = CreatorTransition(
    failed(
        if (merged) "Creator browsing is not available for the linked profiles."
        else "Creator browsing is not available for ${creator?.source?.id?.lowercase()}.",
        CreatorFailureReason.UNSUPPORTED_SOURCE,
        CreatorRequestKind.REFRESH,
        failedMembers = members.mapTo(mutableSetOf()) { it.followKey() },
    ).let { it.copy(feedStates = mapOf(selectedFeed to it.feed)) }
)

private fun CreatorUiState.reconnected(): CreatorTransition {
    if (creator == null || isRefreshing || isPaging) return unchanged()
    val reset = copy(
        feedStates = feedStates.mapValues { (key, state) ->
            if (key != selectedFeed && state.failureReason?.retriesOnReconnect == true) state.withoutFailure() else state
        },
    )
    if (errorMessage == null || failureReason?.retriesOnReconnect != true) return CreatorTransition(reset)
    return reset.reduce(if (canLoadMore) CreatorAction.RetryPage else CreatorAction.Refresh)
}

private fun CreatorUiState.pageLoaded(action: CreatorAction.PageLoaded): CreatorTransition {
    if (activeRequest != action.request) return unchanged()
    val refresh = action.request.kind == CreatorRequestKind.REFRESH
    val known = if (refresh) action.suppliers else suppliers.withSuppliers(action.suppliers)
    val loaded = withLoadedPosts(action.page, refresh, known)
    return CreatorTransition(loaded.copy(
        suppliers = known,
        failedMembers = if (refresh) action.failedMembers else (failedMembers - pagedMembers()) + action.failedMembers,
        activeRequest = null,
    ).updatingFeed {
        it.withoutFailure().copy(
            nextPageToken = action.page.nextPageToken?.takeIf(String::isNotBlank),
            emptyReason = loaded.reasonForNoPosts(),
        )
    })
}

private fun CreatorUiState.withLoadedPosts(page: Page<Post>, refresh: Boolean, known: Map<PostId, Set<String>>): CreatorUiState {
    val shown = if (refresh) FeedCards() else cards
    if (!merged) return copy(heldPosts = emptyList()).updatingFeed { it.copy(cards = shown.refreshedBy(page.items) + page.items) }
    val paging = page.nextPageToken?.takeIf(String::isNotBlank)?.let(::decodeMemberCursors).orEmpty()
        .mapTo(mutableSetOf(), MemberCursor::key)
    val release = releaseByDate(shown.posts, if (refresh) emptyList() else heldPosts, page.items, known, paging)
    return copy(heldPosts = release.held).updatingFeed { it.copy(cards = FeedCards(mergeGroupPosts(shown.posts, release.shown))) }
}

private fun CreatorUiState.pagedMembers(): Set<String> =
    nextPageToken?.takeIf { merged }?.let { token -> decodeMemberCursors(token).mapTo(mutableSetOf(), MemberCursor::key) }.orEmpty()

private fun CreatorUiState.cancelled(action: CreatorAction.RequestCancelled): CreatorTransition {
    if (activeRequest != action.request) return unchanged()
    return CreatorTransition(copy(activeRequest = null).updatingFeed { it.copy(emptyReason = reasonForNoPosts()) })
}

private fun CreatorUiState.reasonForNoPosts(): CreatorEmptyReason? =
    CreatorEmptyReason.NO_RESULTS.takeIf { results.isEmpty() && heldPosts.isEmpty() }

private fun CreatorUiState.nextPage(): CreatorTransition =
    if (creator == null || isPaging || !canLoadMore) unchanged() else beginRequest(CreatorRequestKind.PAGE)

private fun CreatorUiState.beginRequest(kind: CreatorRequestKind): CreatorTransition {
    val selected = requireNotNull(creator)
    val request = CreatorRequestIdentity(nextRequestGeneration, kind, queryHashFor(selected, selectedFeed))
    val token = if (kind == CreatorRequestKind.PAGE) nextPageToken else null
    return CreatorTransition(
        copy(
            nextRequestGeneration = request.generation + 1L,
            activeRequest = request,
        ).updatingFeed { it.withoutFailure().copy(emptyReason = null) },
        CreatorEffect.LoadPage(request, selected, token, selectedFeed, members.ifEmpty { listOf(selected) },
            if (token == null) emptySet() else membersBelowFloor(results + heldPosts, suppliers, pagedMembers())),
    )
}

private fun CreatorUiState.openCreator(action: CreatorAction.OpenCreator): CreatorTransition {
    val first = action.selected?.takeIf { it in action.feeds } ?: action.feeds.firstOrNull() ?: AccountFeed.UPLOADS
    return copy(
        creator = action.creator,
        members = action.members.ifEmpty { listOf(action.creator) },
        failedMembers = emptySet(),
        suppliers = emptyMap(),
        heldPosts = emptyList(),
        feeds = action.feeds,
        selectedFeed = first,
        feedStates = emptyMap(),
        details = null,
    ).beginRequest(CreatorRequestKind.REFRESH)
}

private fun CreatorUiState.detailsLoaded(action: CreatorAction.DetailsLoaded): CreatorTransition {
    if (action.creator != creator) return unchanged()
    val updated = copy(details = action.details)
    val fallback = updated.tabs.firstOrNull()
    return if (fallback == null || updated.selectedFeed in updated.tabs) CreatorTransition(updated) else updated.selectFeed(fallback)
}

private fun CreatorUiState.selectFeed(feed: AccountFeed): CreatorTransition {
    if (creator == null || feed == selectedFeed || feed !in tabs) return unchanged()
    val switched = copy(selectedFeed = feed, activeRequest = null)
    return if (switched.feed.needsLoad) switched.beginRequest(CreatorRequestKind.REFRESH) else CreatorTransition(switched)
}

private fun CreatorUiState.openResult(action: CreatorAction.OpenResult): CreatorTransition {
    val selected = creator ?: return unchanged()
    val posts = action.visibleResults ?: results
    if (action.index !in posts.indices) return unchanged()
    return CreatorTransition(this, CreatorEffect.OpenViewer(
        posts = posts.toList(),
        context = ViewerLaunchContext(
            queryHash = queryHashFor(selected, selectedFeed),
            startIndex = action.index,
            streamSource = ViewerStreamSource.CREATOR_PROFILE,
            scrollOffsetHint = action.scrollOffsetHint,
        ),
        visibilityFilters = action.visibilityFilters,
    ))
}

private fun CreatorUiState.failed(
    message: String,
    reason: CreatorFailureReason,
    request: CreatorRequestKind,
    failedMembers: Set<String> = emptySet(),
): CreatorUiState {
    val unsupported = reason == CreatorFailureReason.UNSUPPORTED_SOURCE
    val kept = if (!unsupported) this else copy(
        failedMembers = emptySet(), suppliers = emptyMap(), heldPosts = emptyList(),
    ).updatingFeed { CreatorFeedState() }
    return kept.copy(failedMembers = kept.failedMembers + failedMembers, activeRequest = null).updatingFeed {
        it.copy(
            errorMessage = message,
            failureReason = reason,
            failedRequest = request,
            emptyReason = CreatorEmptyReason.UNSUPPORTED_SOURCE.takeIf { unsupported },
        )
    }
}

private fun CreatorUiState.unchanged(): CreatorTransition = CreatorTransition(this)

private fun CreatorUiState.queryHashFor(creator: CreatorProfile, feed: AccountFeed): String =
    if (merged) "creator-group:${creatorGroupKey(members)}" else creatorQueryHash(creator, feed)

fun creatorQueryHash(creator: CreatorProfile, feed: AccountFeed = AccountFeed.UPLOADS): String {
    val key = creator.uploadsQuery ?: creator.profileId ?: creator.profileUrl ?: creator.displayName
    val suffix = if (feed == AccountFeed.UPLOADS) "" else ":${feed.name.lowercase()}"
    return "creator:${creator.source.id}:$key$suffix"
}

private fun CreatorUiState.openRelatedResult(action: CreatorAction.OpenRelatedResult): CreatorTransition {
    val request = relatedPosts.requestOrNull ?: return unchanged()
    if (action.index !in action.visibleResults.indices) return unchanged()
    return CreatorTransition(this, CreatorEffect.OpenViewer(
        posts = action.visibleResults.toList(),
        context = relatedViewerContext(request.seed, action.index),
        liveSearchBinding = false,
    ))
}
