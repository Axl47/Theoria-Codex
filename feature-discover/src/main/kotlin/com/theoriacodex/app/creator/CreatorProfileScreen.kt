package com.theoriacodex.app.creator

import com.theoriacodex.app.ui.components.SeenPostsEffect
import com.theoriacodex.app.ui.components.SeenPostsReport
import com.theoriacodex.app.ui.components.FeedGrid
import com.theoriacodex.app.ui.components.FeedGridDivider
import com.theoriacodex.app.ui.components.rememberFeedView
import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.rememberRetainedFeedGridState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.theoriacodex.app.media.animatedDurationRangeLabel
import com.theoriacodex.app.ui.components.FilterChoiceChip
import com.theoriacodex.app.ui.components.FilterSection
import com.theoriacodex.app.ui.components.FeedScrollSignal
import com.theoriacodex.app.ui.components.rememberFeedScrollSignal
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.creator.state.CreatorAction
import com.theoriacodex.app.creator.state.CreatorFailureReason
import com.theoriacodex.app.creator.state.CreatorRequestKind
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.feed.FeedPageDemandInput
import com.theoriacodex.app.ui.components.rememberFeedPageDemand
import com.theoriacodex.app.ui.components.FeedContinueLoading
import com.theoriacodex.app.media.copyTextToClipboard
import com.theoriacodex.app.search.AnimatedDurationRangeControl
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.under
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.components.FeedEmptyTile
import com.theoriacodex.app.ui.components.DismissibleFailure
import com.theoriacodex.app.ui.components.FeedFailureTile
import com.theoriacodex.app.ui.components.FeedFilterFab
import com.theoriacodex.app.ui.components.FeedFilterSheet
import com.theoriacodex.app.triage.triageSeed
import com.theoriacodex.app.ui.navigation.rememberTriageAction
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.creatorGroupKey
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.app.ui.components.FeedPageDemandControl
import com.theoriacodex.app.ui.components.FeedLoadingState
import com.theoriacodex.app.ui.components.DurationRouteEnvironmentEffect
import com.theoriacodex.app.ui.components.FeedPostActionSheet
import com.theoriacodex.app.ui.components.SecondaryScreenAppBar
import com.theoriacodex.app.ui.components.ScrollChromeBox
import com.theoriacodex.app.ui.components.ScrollChromeTopEffect
import com.theoriacodex.app.ui.components.hidesOnScroll
import com.theoriacodex.app.ui.components.pagedFeedFooterMessage
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.app.ui.components.FeedPostCard
import com.theoriacodex.app.ui.components.FeedRelatedPostsShelf
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.RelatedShelfBinding
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreatorProfileScreen(
    state: CreatorUiState,
    followed: Boolean = false,
    onToggleFollow: () -> Unit = {},
    seenAtOpen: Set<String>? = null,
    newPostIds: Set<PostId> = emptySet(),
    onNewPostsSeen: SeenPostsReport? = null,
    marks: FeedMarks,
    pixivUgoiraClient: PixivUgoiraClient? = null,
    durations: FeedDurations = FeedDurations.NONE,
    resolvePostById: (suspend (PostId) -> Post?)? = null,
    onAction: (CreatorAction) -> Unit,
    related: RelatedShelfBinding,
    onOpenUrl: (String) -> Unit,
    linkCandidates: @Composable () -> List<CreatorProfile> = { emptyList() },
    onLink: (CreatorProfile) -> Unit = {},
    onUnlink: (CreatorProfile) -> Unit = {},
    fabRestoreState: FeedFabRestoreState = FeedFabRestoreState(),
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit = {},
) {
    var showLinked by remember { mutableStateOf(false) }
    var selectedActionPost by remember { mutableStateOf<Post?>(null) }
    var showFilterSheet by remember { mutableStateOf(false) }
    val gridState = rememberRetainedFeedGridState(state.retainKey())
    val feed = rememberCreatorFeed(state, related.state, marks, fabRestoreState, durations)
    LaunchedEffect(feed.durationFilterActive) { durations.onFilterChanged(feed.durationFilterActive) }
    DurationRouteEnvironmentEffect(gridState, durations.onEnvironmentChanged)
    val pageDemand = rememberCreatorPageDemand(state, feed, gridState, onAction)
    val creator = state.creator
    if (creator == null) {
        CreatorNotSelected()
        return
    }
    CreatorSeenPosts(state, gridState, newPostIds, onNewPostsSeen) { showFilterSheet || showLinked }
    val cards = rememberFeedCardEnvironment(
        pixivUgoiraClient, feed.durations.knownDurationMsByPostId, durations, resolvePostById,
    )
    val filterScroll = rememberFeedScrollSignal()
    val clearFilters: () -> () -> Unit = { clearCreatorFilters(fabRestoreState, onFabRestoreStateChange) }
    val landscape = state.feeds.isNotEmpty() && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val trailStarts = rememberCreatorTrailStarts(creator)
    Scaffold(
        modifier = Modifier.nestedScroll(filterScroll.connection),
        contentWindowInsets = WindowInsets(0),
        floatingActionButton = {
            CreatorFilterFab(state.selectedFeed, creatorFilterLabels(fabRestoreState, feed), filterScroll, clearFilters) { showFilterSheet = true }
        },
    ) { padding ->
        ScrollChromeBox(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                CreatorBar(state, creator, landscape, followed, onToggleFollow, onOpenUrl, { showLinked = true }, onAction)
                val newSince = rememberNewSinceVisit(state.selectedFeed, feed.visiblePosts, seenAtOpen.takeUnless { state.merged })
                val header = @Composable { CreatorHeader(state, creator, landscape, trailStarts, followed, onToggleFollow, onAction) }
                CreatorFeedBody(state, related, feed, cards, gridState, pageDemand, newSince, header, onAction, onLongPress = { selectedActionPost = it })
            }
        }
    }
    if (showFilterSheet) {
        CreatorFilterSheet(
            fabRestoreState, feed.filters.animatedDurationRange, onFabRestoreStateChange,
            onReset = @Suppress("IgnoredReturnValue") { clearFilters() },
            onTriage = rememberTriageAction(ViewerStreamSource.CREATOR_PROFILE, state.queryHash, feed.triageSeed()),
            onDismiss = { showFilterSheet = false },
        )
    }
    selectedActionPost?.let { post ->
        FeedPostActionSheet(
            post, { selectedActionPost = null }, onShowRelated = { related.controller.show(post) },
            shownCreators = state.members.ifEmpty { listOf(creator) },
        )
    }
    if (showLinked) {
        LinkedProfilesSheet(
            state.members.ifEmpty { listOf(creator) }, state.failedMembers, linkCandidates(), onLink, onUnlink,
        ) { showLinked = false }
    }
}

@Composable
private fun CreatorFilterFab(
    feed: AccountFeed,
    labels: List<String>,
    scrollSignal: FeedScrollSignal,
    onClear: () -> () -> Unit,
    onClick: () -> Unit,
) {
    FeedFilterFab(
        modifier = Modifier.padding(bottom = 8.dp),
        labels = labels,
        contentDescription = "Filter creator ${feed.noun}",
        onClick = onClick,
        onClear = onClear,
        scrollSignal = scrollSignal,
    )
}

@Composable
private fun CreatorSeenPosts(
    state: CreatorUiState,
    gridState: LazyStaggeredGridState,
    newPostIds: Set<PostId>,
    onNewPostsSeen: SeenPostsReport?,
    covered: () -> Boolean,
) {
    onNewPostsSeen?.let { seen ->
        SeenPostsEffect(gridState, newPostIds, seen, state.cards.copies, covered)
    }
}

@Composable
private fun rememberCreatorPageDemand(
    state: CreatorUiState,
    feed: FeedView,
    gridState: LazyStaggeredGridState,
    onAction: (CreatorAction) -> Unit,
) = rememberFeedPageDemand(
    input = FeedPageDemandInput(
        contextKey = state.queryHash.orEmpty(),
        completedGeneration = state.nextRequestGeneration,
        canonicalCount = state.results.size,
        visibleCount = feed.visiblePosts.size,
        canLoadMore = state.canLoadMore,
        ready = state.creator != null && state.queryHash != null,
        refreshing = state.isRefreshing,
        paging = state.isPaging,
        failed = state.errorMessage != null,
        durationsBlockPaging = feed.durations.blocksPaging,
    ),
    filters = feed.filters,
    gridState = gridState,
    projection = feed.related.projection,
    onLoadNextPage = { onAction(CreatorAction.LoadNextPage) },
)

@Composable
private fun rememberCreatorFeed(
    state: CreatorUiState,
    relatedState: RelatedPostsUiState,
    marks: FeedMarks,
    fabRestoreState: FeedFabRestoreState,
    durations: FeedDurations,
): FeedView {
    val animatedOnly = fabRestoreState.animatedOnly
    val hideLiked = fabRestoreState.hideLiked
    val hideSaved = fabRestoreState.hideSaved
    val hideWatched = fabRestoreState.hideWatched
    val durationMinBucket = fabRestoreState.durationMinBucket
    val durationMaxBucket = fabRestoreState.durationMaxBucket
    val visibilityFilters = remember(animatedOnly, hideLiked, hideSaved, hideWatched, durationMinBucket, durationMaxBucket) {
        SearchVisibilityFilters(
            animatedOnly = animatedOnly,
            hideLiked = hideLiked,
            hideSaved = hideSaved,
            hideWatched = hideWatched,
            animatedDurationRange = AnimatedDurationRange(minBucket = durationMinBucket, maxBucket = durationMaxBucket),
        )
    }
    val posts = remember(state.cards, visibilityFilters) { state.cards.under(visibilityFilters) }
    return rememberFeedView(state.retainKey(), posts, visibilityFilters, durations, relatedState, marks)
}

@Composable
private fun CreatorNotSelected() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("No creator selected")
    }
}

private fun creatorFilterLabels(fabRestoreState: FeedFabRestoreState, feed: FeedView): List<String> = listOfNotNull(
    "Animated".takeIf { fabRestoreState.animatedOnly },
    animatedDurationRangeLabel(feed.filters.animatedDurationRange).takeIf { feed.durationFilterActive },
    "Hide liked".takeIf { fabRestoreState.hideLiked },
    "Hide saved".takeIf { fabRestoreState.hideSaved },
    "Hide watched".takeIf { fabRestoreState.hideWatched },
)

private fun clearCreatorFilters(
    previous: FeedFabRestoreState,
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit,
): () -> Unit {
    onFabRestoreStateChange(
        previous.copy(
            animatedOnly = false,
            hideLiked = false,
            hideSaved = false,
            hideWatched = false,
            durationMinBucket = AnimatedDurationRange.Full.normalizedMinBucket,
            durationMaxBucket = AnimatedDurationRange.Full.normalizedMaxBucket,
        ),
    )
    return { onFabRestoreStateChange(previous) }
}

@Composable
private fun CreatorBar(
    state: CreatorUiState,
    creator: CreatorProfile,
    landscape: Boolean,
    followed: Boolean,
    onToggleFollow: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onShowLinked: () -> Unit,
    onAction: (CreatorAction) -> Unit,
) = Box(Modifier.hidesOnScroll().padding(top = 12.dp, bottom = 10.dp)) {
    val onBack = { onAction(CreatorAction.Back) }
    if (landscape) {
        CompactAccountBar(state, creator, followed, onToggleFollow, onOpenUrl, onShowLinked, onBack, onAction)
    } else {
        CreatorAppBar(state, creator, followed, onToggleFollow, onOpenUrl, onShowLinked, onBack)
    }
}

@Composable
private fun CreatorHeader(
    state: CreatorUiState,
    creator: CreatorProfile,
    landscape: Boolean,
    trailStarts: CreatorTrailStarts,
    followed: Boolean,
    onToggleFollow: () -> Unit,
    onAction: (CreatorAction) -> Unit,
) {
    Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (landscape) {
            state.details.shownBio?.let { AccountBio(it) }
        } else if (state.feeds.isNotEmpty()) {
            AccountSection(state, creator, followed, !state.uploadsRefreshing, onToggleFollow, onAction)
        }
        if (state.selectedFeed == AccountFeed.UPLOADS && !state.merged) CreatorTagChips(creator, state.results, trailStarts)
    }
}

@Composable
private fun AccountSection(
    state: CreatorUiState,
    creator: CreatorProfile,
    followed: Boolean,
    followEnabled: Boolean,
    onToggleFollow: () -> Unit,
    onAction: (CreatorAction) -> Unit,
) {
    AccountHeader(creator, state.details, followed, followEnabled, onToggleFollow)
    AccountFeedTabs(state.tabs, state.selectedFeed) { onAction(CreatorAction.SelectFeed(it)) }
}

@Composable
private fun CreatorAppBar(
    state: CreatorUiState,
    creator: CreatorProfile,
    followed: Boolean,
    onToggleFollow: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onShowLinked: () -> Unit,
    onBack: () -> Unit,
) {
    val account = state.feeds.isNotEmpty()
    val members = state.members.ifEmpty { listOf(creator) }
    val failedColor = MaterialTheme.colorScheme.error
    val subtitle = remember(members, state.failedMembers, failedColor) { linkedSubtitle(members, state.failedMembers, failedColor) }
    SecondaryScreenAppBar(
        title = members.first().displayName,
        subtitle = creator.source.displayName().takeUnless { account || members.size > 1 },
        subtitleAnnotated = subtitle.takeIf { members.size > 1 },
        subtitleDescription = linkedSubtitleDescription(members, state.failedMembers).takeIf { members.size > 1 },
        onBack = onBack,
    ) {
        if (!account) CreatorFollowButton(creator, followed, !state.uploadsRefreshing, onToggleFollow, members)
        CreatorLinkActions(members.first(), onOpenUrl, onShowLinked)
    }
}

private fun linkedSubtitle(members: List<CreatorProfile>, failed: Set<String>, failedColor: Color) = buildAnnotatedString {
    members.forEachIndexed { index, member ->
        if (index > 0) append(" · ")
        val name = member.source.displayName()
        if (member.followKey() in failed) withStyle(SpanStyle(color = failedColor)) { append(name) } else append(name)
    }
}

private fun linkedSubtitleDescription(members: List<CreatorProfile>, failed: Set<String>) =
    members.joinToString(", ") { member ->
        member.source.displayName() + if (member.followKey() in failed) " could not load" else ""
    }

@Composable
private fun CompactAccountBar(
    state: CreatorUiState,
    creator: CreatorProfile,
    followed: Boolean,
    onToggleFollow: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onShowLinked: () -> Unit,
    onBack: () -> Unit,
    onAction: (CreatorAction) -> Unit,
) {
    SecondaryScreenAppBar(
        title = creator.displayName,
        subtitle = remember(creator.source, state.details) { accountHeaderText(creator.source, state.details).line },
        leading = { AccountAvatar(creator, state.details?.avatarUrl, COMPACT_AVATAR_SIZE) },
        onBack = onBack,
    ) {
        AccountFeedSegments(state.tabs, state.selectedFeed) { onAction(CreatorAction.SelectFeed(it)) }
        CreatorFollowButton(creator, followed, !state.uploadsRefreshing, onToggleFollow)
        CreatorLinkActions(creator, onOpenUrl, onShowLinked)
    }
}

@Composable
private fun CreatorLinkActions(primary: CreatorProfile, onOpenUrl: (String) -> Unit, onShowLinked: () -> Unit) {
    val profileUrl = primary.profileUrl?.takeIf { it.isNotBlank() }
    if (profileUrl != null) {
        IconButton(onClick = { onOpenUrl(profileUrl) }) {
            Icon(
                imageVector = Icons.Default.OpenInBrowser,
                contentDescription = "Open creator profile in browser",
            )
        }
    }
    CreatorOverflowMenu(profileUrl, primary.canFollow, onShowLinked)
}

@Composable
private fun CreatorOverflowMenu(profileUrl: String?, canLink: Boolean, onShowLinked: () -> Unit) {
    if (profileUrl == null && !canLink) return
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(imageVector = Icons.Default.MoreVert, contentDescription = "More creator actions")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (canLink) {
                DropdownMenuItem(
                    text = { Text("Linked profiles") },
                    leadingIcon = { Icon(Icons.Default.Link, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onShowLinked()
                    },
                )
            }
            if (profileUrl != null) {
                DropdownMenuItem(
                    text = { Text("Share link") },
                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                    onClick = {
                        expanded = false
                        shareCreatorProfile(context = context, profileUrl = profileUrl)
                    },
                )
                DropdownMenuItem(
                    text = { Text("Copy link") },
                    leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                    onClick = {
                        expanded = false
                        copyCreatorProfile(context = context, profileUrl = profileUrl)
                    },
                )
            }
        }
    }
}

@Composable
private fun CreatorFeedBody(
    state: CreatorUiState,
    related: RelatedShelfBinding,
    feed: FeedView,
    cards: FeedCardEnvironment,
    gridState: LazyStaggeredGridState,
    pageDemand: FeedPageDemandControl,
    newSince: PostId?,
    header: @Composable () -> Unit,
    onAction: (CreatorAction) -> Unit,
    onLongPress: (Post) -> Unit,
) {
    val loading = state.isRefreshing && feed.visiblePosts.isEmpty() ||
        state.results.isEmpty() && state.heldPosts.isNotEmpty() && !state.refreshFailed
    val tile: (@Composable () -> Unit)? = when {
        loading -> { { FeedLoadingState() } }

        state.errorMessage != null && (state.refreshFailed || !state.canLoadMore) && feed.visiblePosts.isEmpty() -> {
            {
                FeedFailureTile(
                    state.errorMessage.orEmpty(), onRetry = { onAction(CreatorAction.Refresh) },
                    accountProblem = state.failureReason == CreatorFailureReason.ACCOUNT,
                )
            }
        }

        feed.visiblePosts.isEmpty() && state.errorMessage == null && state.failedMembers.isNotEmpty() &&
            related.state == RelatedPostsUiState.Idle -> {
            { FeedFailureTile(failedMembersMessage(state), onRetry = { onAction(CreatorAction.Refresh) }) }
        }

        feed.visiblePosts.isEmpty() && related.state == RelatedPostsUiState.Idle -> {
            { FeedEmptyTile(message = creatorEmptyMessage(state, feed)) }
        }

        else -> null
    }
    val status = (@Composable { CreatorPagingStatus(state, pageDemand, onAction) }).takeIf { pagingStatusShown(state, pageDemand) }
    if (tile == null) {
        PullToRefreshBox(isRefreshing = state.isRefreshing, onRefresh = { onAction(CreatorAction.Refresh) }) {
            CreatorGrid(
                state, related, feed, cards, gridState, newSince,
                header = { CreatorHeaderWithFailure(state, header, onAction) }, status, onAction, onLongPress,
            )
        }
        return
    }
    val scroll = rememberScrollState()
    if (!loading) ScrollChromeTopEffect(scroll)
    Column(
        modifier = Modifier.fillMaxSize().then(if (loading) Modifier else Modifier.verticalScroll(scroll)),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        header()
        status?.invoke()
        tile()
    }
}

private fun pagingStatusShown(state: CreatorUiState, pageDemand: FeedPageDemandControl) =
    state.pageError != null || pageDemand.showContinue

private val CreatorUiState.refreshFailed: Boolean get() = feed.failedRequest == CreatorRequestKind.REFRESH

private val CreatorUiState.pageError: String? get() = errorMessage?.takeIf { canLoadMore && !refreshFailed }

@Composable
private fun CreatorHeaderWithFailure(state: CreatorUiState, header: @Composable () -> Unit, onAction: (CreatorAction) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        header()
        state.errorMessage?.takeIf { state.refreshFailed }?.let { message -> CreatorFailure(message, state, onAction) }
    }

@Composable
private fun CreatorFailure(message: String, state: CreatorUiState, onAction: (CreatorAction) -> Unit) =
    DismissibleFailure(message) { dismiss ->
        FeedFailureTile(
            message, onRetry = { onAction(CreatorAction.RetryPage) },
            accountProblem = state.failureReason == CreatorFailureReason.ACCOUNT, onDismiss = dismiss,
        )
    }

@Composable
private fun CreatorPagingStatus(state: CreatorUiState, pageDemand: FeedPageDemandControl, onAction: (CreatorAction) -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        state.pageError?.let { message -> CreatorFailure(message, state, onAction) }
        FeedContinueLoading(pageDemand)
    }

private fun failedMembersMessage(state: CreatorUiState): String =
    state.members.filter { it.followKey() in state.failedMembers }
        .map { it.source.displayName() }.distinct().joinToString(", ")
        .let { "Could not load $it" }

@Composable
private fun CreatorGrid(
    state: CreatorUiState,
    related: RelatedShelfBinding,
    feed: FeedView,
    cards: FeedCardEnvironment,
    gridState: LazyStaggeredGridState,
    newSince: PostId?,
    header: @Composable () -> Unit,
    footer: (@Composable () -> Unit)?,
    onAction: (CreatorAction) -> Unit,
    onLongPress: (Post) -> Unit,
) {
    val currentFeed by rememberUpdatedState(feed)
    ScrollChromeTopEffect(gridState)
    FeedGrid(
        view = feed,
        state = gridState,
        divider = newSince?.let { FeedGridDivider(it) { NewSinceVisitDivider() } },
        header = header,
        footer = footer,
        footerMessage = pagedFeedFooterMessage(
            resolvingDurations = feed.durations.readiness.isResolving,
            hasVisibleResults = feed.visiblePosts.isNotEmpty(),
            canLoadMore = state.canLoadMore,
            requestRunning = state.isRefreshing || state.isPaging,
            failed = state.errorMessage != null,
        ),
        post = { index, post ->
            FeedPostCard(
                post = post,
                environment = cards,
                onClick = {
                    onAction(
                        CreatorAction.OpenResult(
                            index = index,
                            scrollOffsetHint = gridState.firstVisibleItemScrollOffset,
                            visibleResults = currentFeed.visiblePosts,
                            visibilityFilters = currentFeed.filters,
                        )
                    )
                },
                onLongPress = { onLongPress(post) },
            )
        },
        shelf = {
            FeedRelatedPostsShelf(related, feed.related, cards, onLongPress)
        },
    )
}

private fun creatorEmptyMessage(state: CreatorUiState, feed: FeedView): String = when {
    feed.durations.readiness.isResolving -> "Resolving durations…"
    state.results.isEmpty() -> "No ${state.selectedFeed.noun} found for this creator."
    !feed.filters.animatedDurationRange.isFullRange ->
        "No animated media found in the selected duration range."
    else -> "No ${state.selectedFeed.noun} match the current filters."
}

private fun CreatorUiState.retainKey(): String =
    selectedFeed.retainKey + if (merged) "|${creatorGroupKey(members)}" else ""

private val AccountFeed.retainKey: String
    get() = if (this == AccountFeed.UPLOADS) "creator" else "creator-${name.lowercase()}"

private val AccountFeed.noun: String get() = name.lowercase()

@Composable
private fun CreatorFilterSheet(
    fabRestoreState: FeedFabRestoreState,
    animatedDurationRange: AnimatedDurationRange,
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit,
    onReset: () -> Unit,
    onTriage: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    FeedFilterSheet(onDismiss = onDismiss, onReset = onReset, onTriage = onTriage) {
        FilterSection("Show") {
            FilterChoiceChip("Animated only", fabRestoreState.animatedOnly) {
                onFabRestoreStateChange(fabRestoreState.copy(animatedOnly = !fabRestoreState.animatedOnly))
            }
            FilterChoiceChip("Hide liked", fabRestoreState.hideLiked) {
                onFabRestoreStateChange(fabRestoreState.copy(hideLiked = !fabRestoreState.hideLiked))
            }
            FilterChoiceChip("Hide saved", fabRestoreState.hideSaved) {
                onFabRestoreStateChange(fabRestoreState.copy(hideSaved = !fabRestoreState.hideSaved))
            }
            FilterChoiceChip("Hide watched", fabRestoreState.hideWatched) {
                onFabRestoreStateChange(fabRestoreState.copy(hideWatched = !fabRestoreState.hideWatched))
            }
        }
        AnimatedDurationRangeControl(
            range = animatedDurationRange,
            onRangeChange = { range ->
                onFabRestoreStateChange(
                    fabRestoreState.copy(
                        durationMinBucket = range.normalizedMinBucket,
                        durationMaxBucket = range.normalizedMaxBucket,
                    ),
                )
            },
        )
    }
}

private fun shareCreatorProfile(context: Context, profileUrl: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, profileUrl)
    }
    context.startActivity(Intent.createChooser(intent, "Share creator profile"))
}

private fun copyCreatorProfile(context: Context, profileUrl: String) {
    if (!copyTextToClipboard(context, "Creator profile", profileUrl)) {
        Toast.makeText(context, "Could not copy creator link", Toast.LENGTH_SHORT).show()
    }
}
