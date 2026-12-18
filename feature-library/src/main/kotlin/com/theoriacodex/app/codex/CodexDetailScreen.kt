package com.theoriacodex.app.codex

import com.theoriacodex.app.ui.components.FeedGrid
import com.theoriacodex.app.ui.components.SeenPostsEffect
import com.theoriacodex.app.ui.components.FeedRelatedPostsShelf
import com.theoriacodex.app.ui.components.FeedPostCard
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.ui.components.rememberFeedView
import com.theoriacodex.app.ui.components.FeedPostFilter
import com.theoriacodex.app.ui.components.FeedView
import com.theoriacodex.app.ui.components.FeedDurations
import androidx.activity.compose.BackHandler
import com.theoriacodex.app.media.CodexOfflineRemovalUndo
import com.theoriacodex.app.media.isAnimatedPost
import com.theoriacodex.domain.model.CodexLanguageFilter
import androidx.compose.runtime.MutableState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import com.theoriacodex.app.ui.components.rememberRetainedFeedGridState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.theoriacodex.app.media.animatedDurationRangeLabel
import com.theoriacodex.app.ui.components.FilterChoiceChip
import com.theoriacodex.app.ui.components.FilterSection
import com.theoriacodex.app.ui.components.SourceFilterChip
import com.theoriacodex.app.ui.components.rememberFeedScrollSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.theoriacodex.app.ui.components.LoadingState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.search.AnimatedDurationRangeControl
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.components.FeedEmptyTile
import com.theoriacodex.app.ui.components.FeedFilterFab
import com.theoriacodex.app.ui.components.FeedFilterSheet
import com.theoriacodex.app.triage.triageSeed
import com.theoriacodex.app.ui.undo.UndoPill
import com.theoriacodex.app.ui.components.FeedScrollSignal
import com.theoriacodex.app.ui.components.DurationRouteEnvironmentEffect
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.related.RelatedShelfBinding
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRuleEdit
import androidx.compose.material.icons.filled.ImageSearch
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

@Composable
private fun CodexUnavailable(loading: Boolean, onBack: () -> Unit) {
    if (loading) return
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Codex not found", style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = onBack) { Text("Back") }
    }
}

sealed interface CodexLoadState {
    data object Ready : CodexLoadState

    data object Loading : CodexLoadState

    data class Failed(val message: String) : CodexLoadState
}

private val CodexLoadState.failure: String? get() = (this as? CodexLoadState.Failed)?.message

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodexDetailScreen(
    codexId: String,
    codexName: String?,
    posts: List<Post>,
    sortMode: CodexSortMode,
    availableSources: Set<SourceKey>,
    pixivUgoiraClient: PixivUgoiraClient? = null,
    durations: FeedDurations = FeedDurations.NONE,
    onOpenViewer: (List<Post>, Int, SearchVisibilityFilters) -> Unit,
    resolvePostById: suspend (PostId) -> Post? = { null },
    onAddPostsToAnotherCodex: (List<Post>) -> Unit,
    onRemovePosts: (List<Post>) -> Unit,
    onSavePostToDevice: (Post) -> Unit,
    onGoToSearch: (() -> Unit)? = null,
    onBack: () -> Unit,
    headerActions: CodexHeaderActions = CodexHeaderActions(null, null, null),
    customHeader: (@Composable (FeedView, LazyStaggeredGridState) -> Unit)? = null,
    customFilters: (@Composable (() -> Unit) -> Unit)? = null,
    customFiltersActive: Boolean = false,
    emptyMessage: String? = null,
    load: CodexLoadState = CodexLoadState.Ready,
    fabRestoreState: FeedFabRestoreState = FeedFabRestoreState(),
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit = {},
    likedPostIds: Set<PostId> = emptySet(),
    newPostIds: Set<PostId> = emptySet(),
    unreadPostIds: Set<PostId> = newPostIds,
    onToggleLike: ((Post) -> Unit)? = null,
    related: RelatedShelfBinding? = null,
    onSearchSites: ((SourceKey, Query) -> Unit)? = null,
    tagSheetRequested: Boolean = false,
    onTagSheetRequestHandled: () -> Unit = {},
    liveOwner: LiveCodexFeedOwner? = null,
    onNewPostsSeen: (suspend (Set<PostId>) -> Unit)? = null,
    covered: () -> Boolean = { false },
    predictedTags: StateFlow<PredictedTagIndex> = PictureTags.None.library,
    usageSorts: Boolean = true,
    smart: CodexSmartMode? = null,
    actionChips: List<CodexActionChip> = emptyList(),
    smartEntries: SmartCodexEntries? = null,
    phraseSearch: PhraseSearch? = null,
    feedPosts: List<Post>? = posts,
) {
    val loading = load != CodexLoadState.Ready
    val overlays = remember { CodexDetailOverlays() }
    var editSelection by rememberCodexEditSelection(posts)
    val gridState = rememberRetainedFeedGridState("codex-detail:$codexId")
    val optionPosts = smart?.library ?: posts
    val options = rememberCodexFilterOptions(optionPosts, availableSources, smart?.rule)
    val filters = remember(fabRestoreState) { fabRestoreState.savedCollectionFilters() }
    val tagFilter = rememberCodexTagFilter(
        codexId, optionPosts.takeUnless { loading && it.isEmpty() }, predictedTags, "Search ${codexName.orEmpty()}".trim(), editSelection.active,
        tagSheetRequested, smart?.tagSelection(LocalCodexCreatorAliases.current), onTagSheetRequestHandled,
    )
    val feed = rememberCodexDetailFeed(
        codexId, feedPosts.orEmpty(), filters, durations, related, sortMode, tagFilter.index, tagFilter.selected.takeIf { smart == null }.orEmpty(),
        phraseSearch?.shown,
    )
    val applyFilters = { updated: CodexCollectionFilters -> onFabRestoreStateChange(fabRestoreState.withCollectionFilters(updated)) }
    if (!loading && smart == null && options.settled) CodexFilterReconciliationEffect(filters, options, applyFilters)
    CodexFeedEffects(feed, sortMode, durations, gridState, phraseSearch?.revision ?: 0, feedPosts != null)
    if (codexName == null) return CodexUnavailable(loading, onBack)
    val filterScroll = rememberFeedScrollSignal()
    val resetAll = { onFabRestoreStateChange(FeedFabRestoreState(sortMode = sortMode.name)) }
    val resetView = smart.viewReset(resetAll) { onFabRestoreStateChange(fabRestoreState.withViewDefaults()) }
    val canRemove = smart == null && customHeader == null
    val viewFilters = if (smart == null) filters else CodexCollectionFilters(animatedDurationRange = filters.animatedDurationRange)
    val chips = CodexDetailChips(
        sortMode, codexSortOptions(posts.any(::isAnimatedPost), sortMode, usageSorts),
        { updatedSort -> onFabRestoreStateChange(fabRestoreState.copy(sortMode = updatedSort.name)) },
        tagFilter,
        rememberCodexTriageAction(codexId, real = canRemove, seed = feed.triageSeed()),
        rememberSortUnfiledAction(codexId, posts),
        actionChips + listOfNotNull(smart?.lookAlikeChip(), smartEntries?.takeUnless { phraseSearch?.applied == true }?.saveChip(filters, tagFilter) { overlays.smartDraft = it }),
        phraseSearch,
    )
    Scaffold(
        modifier = Modifier.nestedScroll(filterScroll.connection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { CodexDetailUndo(codexId) },
        floatingActionButton = {
            CodexDetailFilterFab(
                viewFilters, customFiltersActive, fabRestoreState, filterScroll, resetView, smart, onFabRestoreStateChange,
                onClick = { overlays.filterSheet = true },
            )
        },
    ) { padding ->
        CodexDetailBody(
            padding, codexId, codexName, posts, feed, related, viewFilters.isActive || (smart == null && tagFilter.selected.isNotEmpty()), chips, customHeader, customFiltersActive,
            editSelection, { editSelection = it }, likedPostIds, newPostIds, onToggleLike, load.failure == null && (loading || !tagFilter.ready || feedPosts == null), gridState,
            pixivUgoiraClient, resolvePostById, durations, onOpenViewer, { overlays.actionPost = it }, load.failure ?: emptyMessage ?: phraseSearch?.emptyMessage, headerActions, onBack,
            onAddPostsToAnotherCodex, onRemovePosts.takeIf { canRemove }, liveOwner, onNewPostsSeen, unreadPostIds, load.failure != null, { covered() || overlays.covers() || (tagFilter.known && tagFilter.sheet != null) },
        )
    }
    overlays.FilterSheet(filters, options.sources, options.language, options.fullColor, applyFilters, resetAll, customFilters)
    CodexTagSheets(tagFilter, codexName, availableSources, onSearchSites, phraseSearch?.takeIf { it.ready }, posts.takeUnless { loading && it.isEmpty() })
    val sheetActions = CodexPostSheetActions(
        onGoToSearch, onToggleLike, onSavePostToDevice, { onAddPostsToAnotherCodex(listOf(it)) },
        { post: Post -> onRemovePosts(listOf(post)) }.takeIf { canRemove }, related?.let { shelf -> shelf.controller::show },
    )
    CodexPostOverlays(overlays, sheetActions, smartEntries, predictedTags)
}

@Composable
private fun CodexFeedEffects(
    feed: FeedView,
    sortMode: CodexSortMode,
    durations: FeedDurations,
    gridState: LazyStaggeredGridState,
    phraseRevision: Int,
    phraseReady: Boolean,
) {
    val resolveAllDurations = feed.durationFilterActive || sortMode.usesDuration
    LaunchedEffect(resolveAllDurations) { durations.onFilterChanged(resolveAllDurations) }
    DurationRouteEnvironmentEffect(gridState, durations.onEnvironmentChanged)
    PhraseScrollEffect(phraseRevision, phraseReady, gridState)
}

private fun CodexSmartMode?.viewReset(resetAll: () -> Unit, resetDurations: () -> Unit): () -> Unit =
    if (this == null) resetAll else resetDurations

private class CodexFilterOptions(val sources: List<SourceKey>, val language: Boolean, val fullColor: Boolean, val settled: Boolean)

private class CodexTagFilterSupport(val posts: List<Post>, val language: Boolean, val fullColor: Boolean)

@Composable
private fun rememberCodexFilterOptions(posts: List<Post>, availableSources: Set<SourceKey>, rule: SmartCodexRule?): CodexFilterOptions {
    val offered = remember(posts, availableSources) { codexSearchSourceOptions(posts, availableSources).map(CodexSearchSourceOption::source) }
    val support by produceState<CodexTagFilterSupport?>(null, posts) {
        value = withContext(Dispatchers.Default) {
            CodexTagFilterSupport(posts, supportsCodexLanguageFilter(posts), supportsCodexFullColorFilter(posts))
        }
    }
    return remember(offered, rule, support, posts) {
        CodexFilterOptions(
            (offered + listOfNotNull(rule?.source)).distinct(),
            support?.language == true || (rule != null && rule.language != CodexLanguageFilter.ANY),
            support?.fullColor == true || rule?.fullColorOnly == true,
            settled = support?.posts == posts,
        )
    }
}

@Composable
private fun CodexDetailUndo(codexId: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CodexOfflineRemovalUndo(codexId = codexId)
        UndoPill(CodexUndoAnchors.detail(codexId))
    }
}

@Composable
private fun rememberCodexEditSelection(posts: List<Post>): MutableState<CodexEditSelection> {
    val selection = remember { mutableStateOf(CodexEditSelection()) }
    LaunchedEffect(posts.map(Post::id)) {
        selection.value = selection.value.retainAvailable(posts.mapTo(mutableSetOf(), Post::id))
    }
    BackHandler(enabled = selection.value.active) { selection.value = selection.value.exit() }
    return selection
}

@Composable
private fun CodexDetailBody(
    padding: PaddingValues,
    codexId: String,
    codexName: String,
    posts: List<Post>,
    feed: FeedView,
    related: RelatedShelfBinding?,
    filtersActive: Boolean,
    chips: CodexDetailChips,
    customHeader: (@Composable (FeedView, LazyStaggeredGridState) -> Unit)?,
    customFiltersActive: Boolean,
    editSelection: CodexEditSelection,
    onEditSelectionChange: (CodexEditSelection) -> Unit,
    likedPostIds: Set<PostId>,
    newPostIds: Set<PostId>,
    onToggleLike: ((Post) -> Unit)?,
    loading: Boolean,
    gridState: LazyStaggeredGridState,
    pixivUgoiraClient: PixivUgoiraClient?,
    resolvePostById: suspend (PostId) -> Post?,
    durations: FeedDurations,
    onOpenViewer: (List<Post>, Int, SearchVisibilityFilters) -> Unit,
    onOpenPostActions: (Post) -> Unit,
    emptyMessage: String?,
    headerActions: CodexHeaderActions,
    onBack: () -> Unit,
    onAddPostsToAnotherCodex: (List<Post>) -> Unit,
    onRemovePosts: ((List<Post>) -> Unit)?,
    liveOwner: LiveCodexFeedOwner?,
    onNewPostsSeen: (suspend (Set<PostId>) -> Unit)?,
    unreadPostIds: Set<PostId>,
    readFailed: Boolean,
    covered: () -> Boolean,
) {
    val focusManager = LocalFocusManager.current
    Column(
        modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 12.dp)
            .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (customHeader != null) {
            customHeader(feed, gridState)
        } else CodexEditableHeader(
            codexId, codexName, posts, feed.visiblePosts, (filtersActive || customFiltersActive) && !feed.countPending, editSelection, headerActions,
            onEditSelectionChange, onBack, onAddPostsToAnotherCodex, onRemovePosts, readFailed,
        )
        val chipsWanted = posts.isNotEmpty() || chips.tagFilter.selected.isNotEmpty() || chips.actionChips.isNotEmpty() || chips.phraseSearch?.applied == true
        if (chipsWanted && !editSelection.active) CodexDetailChipRow(chips)
        val cards = rememberFeedCardEnvironment(
            pixivUgoiraClient, likedPostIds, feed.durations.knownDurationMsByPostId, durations, onToggleLike,
            newPostIds = newPostIds,
        )
        val currentSelection by rememberUpdatedState(editSelection)
        val currentVisiblePosts by rememberUpdatedState(feed.visiblePosts)
        val currentFilters by rememberUpdatedState(feed.filters)
        val grid = @Composable {
            CodexDetailGrid(
                feed, cards, posts.isEmpty(), loading, editSelection, gridState, resolvePostById,
                { index ->
                    liveOwner?.keptScrolled()
                    onOpenViewer(currentVisiblePosts, index, currentFilters)
                },
                { postId -> onEditSelectionChange(currentSelection.toggle(postId)) },
                onEditSelectionChange, onOpenPostActions, emptyMessage, related,
            )
        }
        onNewPostsSeen?.let { SeenPostsEffect(gridState, unreadPostIds, it, covered) }
        if (liveOwner == null) {
            grid()
        } else {
            ShowNewestAfterRefresh(liveOwner) { gridState.scrollToItem(0) }
            KeepScrolledKeptPage(liveOwner) {
                gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0 || gridState.isScrollInProgress
            }
            LiveCodexRefreshBox(listOf(liveOwner), Modifier.fillMaxSize(), grid)
        }
    }
}

@Composable
private fun CodexDetailFilterFab(
    filters: CodexCollectionFilters,
    customFiltersActive: Boolean,
    fabRestoreState: FeedFabRestoreState,
    filterScroll: FeedScrollSignal,
    resetFilters: () -> Unit,
    smart: CodexSmartMode?,
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit,
    onClick: () -> Unit,
) {
    val latest by rememberUpdatedState(fabRestoreState)
    val change by rememberUpdatedState(onFabRestoreStateChange)
    if (smart != null && smart.rule == null) return
    FeedFilterFab(
        modifier = Modifier.padding(bottom = 8.dp),
        labels = codexFilterLabels(filters, customFiltersActive),
        contentDescription = "Filter and sort",
        onClick = onClick,
        onClear = {
            val previous = fabRestoreState
            resetFilters()
            ({ change(if (smart != null) latest.withDurations(previous) else previous) })
        },
        scrollSignal = filterScroll,
    )
}

private data class CodexPostFilter(
    val filters: CodexCollectionFilters,
    val index: CodexTagIndex?,
    val tagKeys: List<String>,
) : FeedPostFilter {
    override fun filter(posts: List<Post>, knownDurationMsByPostId: Map<PostId, Long>): List<Post> {
        val collection = filterCodexCollectionPosts(posts, filters, knownDurationMsByPostId)
        return when {
            tagKeys.isEmpty() -> collection
            index == null -> emptyList()
            else -> index.filter(collection, tagKeys)
        }
    }
}

@Composable
internal fun rememberCodexDetailFeed(
    codexId: String,
    posts: List<Post>,
    filters: CodexCollectionFilters,
    durations: FeedDurations,
    relatedShelf: RelatedShelfBinding?,
    sortMode: CodexSortMode,
    tagIndex: CodexTagIndex? = null,
    tagKeys: List<String> = emptyList(),
    maxVisible: Int? = null,
): FeedView {
    val visibility = remember(filters.animatedOnly, filters.animatedDurationRange) { filters.visibility() }
    return rememberFeedView(
        "codex-detail:$codexId", posts, visibility, durations, relatedShelf?.state ?: RelatedPostsUiState.Idle,
        revealInOrder = !sortMode.usesDuration,
        postFilter = remember(filters, tagIndex.takeIf { tagKeys.isNotEmpty() }, tagKeys) {
            CodexPostFilter(filters, tagIndex.takeIf { tagKeys.isNotEmpty() }, tagKeys)
        },
        maxVisible = maxVisible,
    )
}

private fun FeedFabRestoreState.withViewDefaults() = withDurations(FeedFabRestoreState())

private fun FeedFabRestoreState.withDurations(from: FeedFabRestoreState) =
    copy(durationMinBucket = from.durationMinBucket, durationMaxBucket = from.durationMaxBucket)

private fun CodexSmartMode.tagSelection(aliases: List<List<CreatorProfile>>): CodexTagSelection {
    val stored = rule?.tags.orEmpty()
    val shown = stored.map(aliases::currentTagKey).distinct()
    return CodexTagSelection(shown) { next ->
        val removed = shown - next.toSet()
        stored.filter { aliases.currentTagKey(it) in removed }.forEach { onEdit(SmartRuleEdit.RemoveTag(it)) }
        (next - shown.toSet()).forEach { onEdit(SmartRuleEdit.AddTag(it)) }
    }
}

private fun CodexSmartMode.lookAlikeChip(): CodexActionChip? = rule?.lookAlike?.let {
    CodexActionChip("look-alikes", "Look-alikes", Icons.Default.ImageSearch, { onEdit(SmartRuleEdit.RemoveLookAlike) }, closes = true)
}

private fun FeedFabRestoreState.withCollectionFilters(updated: CodexCollectionFilters) = copy(
    animatedOnly = updated.animatedOnly,
    durationMinBucket = updated.animatedDurationRange.normalizedMinBucket,
    durationMaxBucket = updated.animatedDurationRange.normalizedMaxBucket,
    source = updated.source?.id,
    language = updated.language.name,
    fullColorOnly = updated.fullColorOnly,
)

@Composable
private fun CodexFilterReconciliationEffect(
    filters: CodexCollectionFilters,
    options: CodexFilterOptions,
    onFiltersChange: (CodexCollectionFilters) -> Unit,
) {
    LaunchedEffect(options) {
        val reconciled = filters.copy(
            source = filters.source?.takeIf(options.sources::contains),
            language = filters.language.takeIf { options.language } ?: CodexLanguageFilter.ANY,
            fullColorOnly = filters.fullColorOnly && options.fullColor,
        )
        if (reconciled != filters) onFiltersChange(reconciled)
    }
}

@Composable
private fun CodexDetailGrid(
    feed: FeedView,
    cards: FeedCardEnvironment,
    collectionIsEmpty: Boolean,
    loading: Boolean,
    editSelection: CodexEditSelection,
    gridState: androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState,
    resolvePostById: suspend (PostId) -> Post?,
    onOpenViewer: (Int) -> Unit,
    onToggleSelection: (PostId) -> Unit,
    onSelectionChange: (CodexEditSelection) -> Unit,
    onOpenPostActions: (Post) -> Unit,
    emptyMessage: String?,
    relatedShelf: RelatedShelfBinding?,
) {
    val posts = feed.visiblePosts
    val resolvingDurations = feed.durations.readiness.isResolving
    if (posts.isEmpty()) return CodexDetailEmptyState(collectionIsEmpty, loading, resolvingDurations, emptyMessage)
    val footerMessage = if (resolvingDurations) "Resolving durations…" else null
    val postIds = remember(posts) { posts.map(Post::id) }
    val dragSelect = if (relatedShelf == null) Modifier.codexDragSelect(gridState, postIds, editSelection, onSelectionChange) else Modifier
    FeedGrid(
        view = feed,
        state = gridState,
        footerMessage = footerMessage,
        modifier = Modifier.fillMaxSize().then(dragSelect),
        shelf = { relatedShelf?.let { FeedRelatedPostsShelf(it, feed.related, cards, onOpenPostActions) } },
    ) { index, post ->
        CodexSelectablePostCard(
            post = post,
            cards = cards,
            index = index,
            editing = editSelection.active,
            selected = post.id in editSelection.selectedPostIds,
            resolvePostById = resolvePostById,
            onOpenViewer = onOpenViewer,
            onToggleSelection = onToggleSelection,
            onOpenPostActions = onOpenPostActions,
        )
    }
}

@Composable
private fun CodexDetailEmptyState(collectionIsEmpty: Boolean, loading: Boolean, resolvingDurations: Boolean, emptyMessage: String?) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Box(Modifier.fillParentMaxSize()) {
                if (loading) {
                    LoadingState(Modifier.fillMaxSize())
                } else {
                    FeedEmptyTile(
                        title = "No matching posts".takeUnless { emptyMessage != null || collectionIsEmpty },
                        message = emptyMessage ?: when {
                            collectionIsEmpty -> "No posts"
                            resolvingDurations -> "Resolving durations…"
                            else -> "Adjust your filters"
                        },
                        contentPadding = 24.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun CodexSelectablePostCard(
    post: Post,
    cards: FeedCardEnvironment,
    index: Int,
    editing: Boolean,
    selected: Boolean,
    resolvePostById: suspend (PostId) -> Post?,
    onOpenViewer: (Int) -> Unit,
    onToggleSelection: (PostId) -> Unit,
    onOpenPostActions: (Post) -> Unit,
) {
    val viewerReturn = LocalViewerReturnTransition.current
    Box {
        CompositionLocalProvider(LocalViewerReturnTransition provides viewerReturn.takeUnless { editing }) {
            FeedPostCard(
                post = post,
                environment = cards,
                onClick = {
                    if (editing) onToggleSelection(post.id) else onOpenViewer(index)
                },
                onLongPress = { if (!editing) onOpenPostActions(post) },
                showSourceBadge = true,
                likeEnabled = !editing,
                refreshOnPreviewError = true,
                resolvePostById = resolvePostById,
            )
        }
        if (editing) CodexSelectionMarker(selected)
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.CodexSelectionMarker(selected: Boolean) {
    Box(
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(8.dp)
            .size(32.dp)
            .background(
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
            contentDescription = if (selected) "Selected" else "Not selected",
            tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
internal fun CodexFilterSheet(
    filters: CodexCollectionFilters,
    sourceOptions: List<SourceKey>,
    supportsLanguage: Boolean,
    supportsFullColor: Boolean,
    onFiltersChange: (CodexCollectionFilters) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    followedFilters: (@Composable () -> Unit)? = null,
) {
    FeedFilterSheet(onDismiss = onDismiss, onReset = onReset, modifier = Modifier.testTag("codex-filter-scroll")) {
        FilterSection("Show") {
            FilterChoiceChip("Animated only", filters.animatedOnly) {
                onFiltersChange(filters.copy(animatedOnly = !filters.animatedOnly))
            }
            if (supportsFullColor) {
                FilterChoiceChip("Full color", filters.fullColorOnly) {
                    onFiltersChange(filters.copy(fullColorOnly = !filters.fullColorOnly))
                }
            }
        }
        AnimatedDurationRangeControl(
            range = filters.animatedDurationRange,
            onRangeChange = { range -> onFiltersChange(filters.copy(animatedDurationRange = range)) },
        )
        if (followedFilters != null) {
            followedFilters()
        } else {
            FilterSection("Source") {
                FilterChoiceChip("All", filters.source == null) { onFiltersChange(filters.copy(source = null)) }
                sourceOptions.forEach { source ->
                    SourceFilterChip(source, filters.source == source) { onFiltersChange(filters.copy(source = source)) }
                }
            }
        }
        if (supportsLanguage) {
            FilterSection("Language") {
                CodexLanguageFilter.entries.forEach { option ->
                    FilterChoiceChip(option.displayLabel(), filters.language == option) {
                        onFiltersChange(filters.copy(language = option))
                    }
                }
            }
        }
    }
}

internal fun codexFilterLabels(
    filters: CodexCollectionFilters,
    customFiltersActive: Boolean,
): List<String> = listOfNotNull(
    "Animated".takeIf { filters.animatedOnly },
    animatedDurationRangeLabel(filters.animatedDurationRange).takeIf { !filters.animatedDurationRange.isFullRange },
    "Full color".takeIf { filters.fullColorOnly },
    filters.source?.displayName(),
    filters.language.displayLabel().takeIf { filters.language != CodexLanguageFilter.ANY },
    "Selection".takeIf { customFiltersActive },
)

private fun CodexLanguageFilter.displayLabel(): String = when (this) {
    CodexLanguageFilter.ANY -> "Any"
    CodexLanguageFilter.ENGLISH -> "English"
    CodexLanguageFilter.CHINESE -> "Chinese"
    CodexLanguageFilter.JAPANESE -> "Japanese"
}
