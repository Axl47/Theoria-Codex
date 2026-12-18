package com.theoriacodex.app.search

import com.theoriacodex.app.search.omnibox.OmniboxEntry
import com.theoriacodex.app.related.RelatedShelfBinding
import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.rememberRetainedFeedGridState
import com.theoriacodex.app.ui.components.SeenPostsEffect
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.tags.PostTagActionSection
import com.theoriacodex.app.ui.components.CollapsingSearchChrome
import com.theoriacodex.app.ui.components.DurationRouteEnvironmentEffect
import com.theoriacodex.app.ui.components.FeedFilterFab
import com.theoriacodex.app.triage.triageSeed
import com.theoriacodex.app.ui.navigation.rememberTriageAction
import com.theoriacodex.app.ui.components.FeedPageDemandControl
import com.theoriacodex.app.ui.components.FeedScrollSignal
import com.theoriacodex.app.ui.components.PostActionSheet
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.ui.components.rememberFeedScrollSignal
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.FavoriteTagEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    state: SearchUiState,
    related: RelatedShelfBinding,
    onAction: (SearchAction) -> Unit,
    resolvePostById: suspend (PostId) -> Post?,
    recoverPostMedia: suspend (Post, ImageRef) -> Post?,
    pixivUgoiraClient: PixivUgoiraClient? = null,
    marks: FeedMarks = FeedMarks.NONE,
    favoriteTags: List<FavoriteTagEntry> = emptyList(),
    durations: FeedDurations = FeedDurations.NONE,
    onToggleLike: ((Post) -> Unit)? = null,
    onRequestSaveToCodex: (Post) -> Unit,
    onOpenSourceAccounts: () -> Unit = {},
    onAddFavoriteTag: (SourceKey, List<String>, String?) -> Unit = { _, _, _ -> },
    onRemoveFavoriteTag: (SourceKey, List<String>) -> Unit = { _, _ -> },
    onRenameFavoriteTag: (SourceKey, List<String>, String) -> Unit = { _, _, _ -> },
    fabRestoreState: FeedFabRestoreState = FeedFabRestoreState(),
    onFabRestoreStateChange: (FeedFabRestoreState) -> Unit = {},
    oldSearchBar: Boolean = false,
    composerOpen: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    savedSearches: List<SavedSearchEntry> = emptyList(),
    onOpenSavedSearch: (SavedSearchEntry) -> Unit = {},
    onPlaySavedSearch: ((SavedSearchEntry) -> Unit)? = null,
    onSaveSearch: (String, RecentSearchEntry) -> Unit = { _, _ -> },
    onUpdateSavedSearch: (SavedSearchEntry, RecentSearchEntry) -> Unit = { _, _ -> },
    onManageSavedSearches: () -> Unit = {},
    omnibox: @Composable () -> List<OmniboxEntry> = { emptyList() },
    sourceMix: SearchSourceMix? = null,
    newPostIds: Set<PostId> = emptySet(),
    onNewPostsSeen: (suspend (Set<PostId>) -> Unit)? = null,
    onNavigateBack: (() -> Unit)? = null,
) {
    val chrome = rememberSearchChromeState(composerOpen)
    val actionPost = remember { SearchActionPostState() }
    val inputFocus = rememberSearchInputFocus()
    val scope = rememberCoroutineScope()
    val gridState = rememberRetainedFeedGridState("search")
    onNewPostsSeen?.let { SeenPostsEffect(gridState, newPostIds, it, covered = { composerOpen.value || chrome.showFilterSheet }, visit = state.query.appliedQueryHash) }
    SearchTabReselectEffect(state.restoration, gridState, onAction)
    val feed = rememberSearchFeed(state, related.state, fabRestoreState, marks, durations)
    val results by rememberUpdatedState(state.content.results)
    val serverFilters = state.query.serverFilters()
    val filterScroll = rememberFeedScrollSignal()
    LaunchedEffect(feed.animatedDurationFilterActive) { durations.onFilterChanged(feed.animatedDurationFilterActive) }
    DurationRouteEnvironmentEffect(gridState, durations.onEnvironmentChanged)
    val pageDemand = rememberSearchScrollAndPaging(state, feed, gridState, durations.resolveInBackground, onAction)
    SearchPlayEffect(state, feed, pageDemand.showContinue, onAction)
    SearchScrollDismissEffect(gridState, chrome, inputFocus)
    val applyDraft = { chrome.applyDraft(inputFocus, onAction) }
    val filterActions = SearchFilterActions(state, fabRestoreState, rememberUpdatedState(serverFilters), onAction, onFabRestoreStateChange)
    val sourcePicker: @Composable () -> Unit = {
        SearchScreenSourcePicker(state, chrome, inputFocus, sourceMix != null, onOpenSourceAccounts, onAction)
    }
    Scaffold(
        modifier = Modifier.nestedScroll(filterScroll.connection),
        contentWindowInsets = WindowInsets(0),
        floatingActionButton = {
            SearchFilterFab(searchFilterLabels(serverFilters, feed, fabRestoreState), filterScroll, { filterActions.clearFilters(serverFilters) }) {
                inputFocus.clear()
                chrome.showFilterSheet = true
            }
        }
    ) { padding ->
        SearchChromeLayout(
            padding, state, related, feed, fabRestoreState, chrome, oldSearchBar, sourcePicker, gridState, pageDemand, inputFocus,
            pixivUgoiraClient, marks.liked, durations, onToggleLike, resolvePostById, recoverPostMedia, onAction, onNavigateBack,
        ) { post ->
            inputFocus.clear()
            actionPost.open(post, results, scope, resolvePostById)
        }
    }
    actionPost.post?.let { post ->
        SearchPostSheet(post, actionPost, state, related, onAction, onRequestSaveToCodex, onAddFavoriteTag, onToggleLike)
    }
    if (chrome.composerOpen) {
        val saved = composerSavedSearches(state, savedSearches, onSaveSearch, onUpdateSavedSearch, onManageSavedSearches, onOpenSavedSearch, onPlaySavedSearch) { chrome.closeComposer(onAction) }
        SearchComposerDialog(state, feed, chrome, gridState, sourcePicker, applyDraft, onAction, onOpenSourceAccounts, saved,
            favoriteTags, onAddFavoriteTag, onRemoveFavoriteTag, onRenameFavoriteTag, omnibox() + sourceMixCommands(state, chrome, sourceMix, onAction))
    }
    SearchSideSheets(state, chrome, favoriteTags, sourceMix, onAction, onRemoveFavoriteTag, onRenameFavoriteTag)
    if (chrome.showFilterSheet) {
        val onTriage = rememberTriageAction(
            ViewerStreamSource.SEARCH, state.query.appliedQueryHash.takeIf(String::isNotBlank), feed.view.triageSeed(),
        )
        SearchFilterSheet(state, feed, fabRestoreState, onAction, onFabRestoreStateChange, filterActions::resetFilterDraft, onTriage) {
            chrome.showFilterSheet = false
            onAction(SearchAction.SettleSearch)
        }
    }
}

@Composable
private fun SearchSideSheets(
    state: SearchUiState,
    chrome: SearchChromeState,
    favoriteTags: List<FavoriteTagEntry>,
    sourceMix: SearchSourceMix?,
    onAction: (SearchAction) -> Unit,
    onRemoveFavoriteTag: (SourceKey, List<String>) -> Unit,
    onRenameFavoriteTag: (SourceKey, List<String>, String) -> Unit,
) {
    if (chrome.showFavoriteTagSheet) {
        SearchFavoriteTags(state, favoriteTags, onAction, onRemoveFavoriteTag, onRenameFavoriteTag) { chrome.showFavoriteTagSheet = false }
    }
    SearchSourceMixSheet(state, chrome, sourceMix)
}

@Composable
private fun SearchScrollDismissEffect(gridState: LazyStaggeredGridState, chrome: SearchChromeState, inputFocus: SearchInputFocus) {
    LaunchedEffect(gridState) {
        snapshotFlow { gridState.isScrollInProgress }.collectLatest { scrolling ->
            if (scrolling) {
                chrome.searchBarDismissedByScroll = true
                inputFocus.clear()
            }
        }
    }
}

@Composable
private fun SearchFilterFab(
    labels: List<String>,
    scrollSignal: FeedScrollSignal,
    onClear: () -> () -> Unit,
    onClick: () -> Unit,
) {
    FeedFilterFab(
        modifier = Modifier.padding(bottom = 8.dp),
        labels = labels,
        contentDescription = "Filter and sort",
        onClick = onClick,
        onClear = onClear,
        scrollSignal = scrollSignal,
    )
}

@Composable
private fun SearchChromeLayout(
    padding: PaddingValues,
    state: SearchUiState,
    related: RelatedShelfBinding,
    feed: SearchFeed,
    fabRestoreState: FeedFabRestoreState,
    chrome: SearchChromeState,
    oldSearchBar: Boolean,
    sourcePicker: @Composable () -> Unit,
    gridState: LazyStaggeredGridState,
    pageDemand: FeedPageDemandControl,
    inputFocus: SearchInputFocus,
    pixivUgoiraClient: PixivUgoiraClient?,
    likedPostIds: Set<PostId>,
    durations: FeedDurations,
    onToggleLike: ((Post) -> Unit)?,
    resolvePostById: suspend (PostId) -> Post?,
    recoverPostMedia: suspend (Post, ImageRef) -> Post?,
    onAction: (SearchAction) -> Unit,
    onNavigateBack: (() -> Unit)?,
    openPostActions: (Post) -> Unit,
) {
    CollapsingSearchChrome(
        expanded = !chrome.searchBarDismissedByScroll,
        legacy = oldSearchBar,
        onExpand = { chrome.composerOpen = true },
        trailingControl = sourcePicker,
        horizontalPadding = 16.dp,
        modifier = Modifier.fillMaxSize().padding(padding)
            .padding(top = if (oldSearchBar) 6.dp else 0.dp, bottom = 8.dp),
        inputField = { SearchChromeInput(state, feed, fabRestoreState, chrome, oldSearchBar, sourcePicker, onAction, onNavigateBack) },
    ) {
        val cards = rememberFeedCardEnvironment(
            pixivUgoiraClient, likedPostIds, feed.durationMetadata.knownDurationMsByPostId, durations, onToggleLike,
        )
        SearchResultsBody(
            state, related, feed, cards, gridState, pageDemand, inputFocus, resolvePostById, recoverPostMedia, onAction,
            openPostActions, composerOpen = chrome.composerOpen,
        )
    }
}

@Composable
internal fun rememberSearchChromeState(composerOpen: MutableState<Boolean>): SearchChromeState {
    val barDismissed = rememberSaveable { mutableStateOf(false) }
    return remember(composerOpen, barDismissed) { SearchChromeState(composerOpen, barDismissed) }
}

@Stable
internal class SearchChromeState(composerOpen: MutableState<Boolean>, searchBarDismissedByScroll: MutableState<Boolean>) {
    var composerOpen by composerOpen
    var searchBarDismissedByScroll by searchBarDismissedByScroll
    var showFilterSheet by mutableStateOf(false)
    var showFavoriteTagSheet by mutableStateOf(false)
    var showSourceMix by mutableStateOf(false)

    fun closeComposer(onAction: (SearchAction) -> Unit) {
        onAction(SearchAction.EndSavedSearchEdit)
        onAction(SearchAction.ClearAutocomplete)
        onAction(SearchAction.SettleSearch)
        composerOpen = false
        searchBarDismissedByScroll = false
    }

    fun applyDraft(inputFocus: SearchInputFocus, onAction: (SearchAction) -> Unit) {
        inputFocus.clear(force = true)
        onAction(SearchAction.EndSavedSearchEdit)
        onAction(SearchAction.ApplyDraft)
        composerOpen = false
        searchBarDismissedByScroll = false
    }
}

@Composable
private fun SearchComposerDialog(
    state: SearchUiState,
    feed: SearchFeed,
    chrome: SearchChromeState,
    gridState: LazyStaggeredGridState,
    sourcePicker: @Composable () -> Unit,
    applyDraft: () -> Unit,
    onAction: (SearchAction) -> Unit,
    onOpenSourceAccounts: () -> Unit,
    savedSearches: ComposerSavedSearches,
    favoriteTags: List<FavoriteTagEntry>,
    onAddFavoriteTag: (SourceKey, List<String>, String?) -> Unit,
    onRemoveFavoriteTag: (SourceKey, List<String>) -> Unit,
    onRenameFavoriteTag: (SourceKey, List<String>, String) -> Unit,
    omnibox: List<OmniboxEntry>,
) {
    val scope = rememberCoroutineScope()
    val favoriteSections = rememberFavoriteTagSections(state, favoriteTags)
    val resetScroll = { scope.launch { resetSearchScroll(feed.visibleResults, gridState, state.restoration, onAction) } }
    SearchComposer(
        state, onAction, sourcePicker, applyDraft,
        onReset = {
            onAction(SearchAction.ClearDraft)
            chrome.showFilterSheet = false
            resetScroll()
        },
        onUndo = {
            onAction(SearchAction.UndoSearch)
            chrome.showFilterSheet = false
        },
        onManageSavedTags = { chrome.showFavoriteTagSheet = true },
        onOpenSourceAccounts = onOpenSourceAccounts,
        onDismiss = { chrome.closeComposer(onAction) },
        savedSearches = savedSearches,
        savedTags = ComposerSavedTags(
            entries = favoriteSections.flatMap(FavoriteTagSection::entries).distinctBy(FavoriteTagEntry::key),
            saveSource = savedTagSource(state),
            onSave = onAddFavoriteTag,
            onRemove = onRemoveFavoriteTag,
            onRename = onRenameFavoriteTag,
        ),
        omnibox = omnibox,
        onOpenFilters = { chrome.showFilterSheet = true },
    )
}

@Composable
private fun SearchScreenSourcePicker(
    state: SearchUiState,
    chrome: SearchChromeState,
    inputFocus: SearchInputFocus,
    mixable: Boolean,
    onOpenSourceAccounts: () -> Unit,
    onAction: (SearchAction) -> Unit,
) {
    SearchSourcePicker(
        draftSourceScope = state.query.draftSourceScope,
        sources = state.query.availableSources,
        unifiedSources = state.query.unifiedSources,
        onOpen = { inputFocus.clear() },
        onOpenSourceMix = { chrome.showSourceMix = true }.takeIf { mixable && state.searchesUnified },
        onModeSelected = { mode ->
            chrome.searchBarDismissedByScroll = false
            onAction(SearchAction.SelectMode(mode))
        },
        onSourcesSelected = { sources ->
            chrome.searchBarDismissedByScroll = false
            onAction(SearchAction.SelectTemporarySources(sources))
        },
        onTemporarySourceToggled = { source ->
            chrome.searchBarDismissedByScroll = false
            onAction(SearchAction.ToggleTemporarySource(source))
        },
        outcome = state.partialSourceOutcome,
        recovery = SearchSourceRecovery(
            retryEnabled = state.execution.activeRequestId == null,
            onRetrySource = { onAction(SearchAction.RetrySource(it)) },
            onOpenAccounts = onOpenSourceAccounts,
        ),
    )
}

@Composable
private fun SearchChromeInput(
    state: SearchUiState,
    feed: SearchFeed,
    fabRestoreState: FeedFabRestoreState,
    chrome: SearchChromeState,
    oldSearchBar: Boolean,
    sourcePicker: @Composable () -> Unit,
    onAction: (SearchAction) -> Unit,
    onNavigateBack: (() -> Unit)?,
) {
    SearchSummaryBar(
        onNavigateBack = onNavigateBack,
        summary = collapsedSearchContextSummary(state.query.draft, activeSearchFilterCount(state, feed, fabRestoreState)),
        validationMessage = state.validationMessage,
        history = SearchBarHistory(state.canUndoSearch, state.canRedoSearch) { back ->
            onAction(if (back) SearchAction.UndoSearch else SearchAction.RedoSearch)
        },
        onOpen = { chrome.composerOpen = true },
        trailing = { if (oldSearchBar) sourcePicker() },
    )
}

@Composable
private fun SearchPostSheet(
    post: Post,
    actionPost: SearchActionPostState,
    state: SearchUiState,
    related: RelatedShelfBinding,
    onAction: (SearchAction) -> Unit,
    onRequestSaveToCodex: (Post) -> Unit,
    onAddFavoriteTag: (SourceKey, List<String>, String?) -> Unit,
    onToggleLike: ((Post) -> Unit)?,
) {
    PostActionSheet(
        post = post,
        onDismiss = actionPost::dismiss,
        onToggleLike = onToggleLike,
        onSaveToCodex = onRequestSaveToCodex,
        saveToCodexQuery = state.query.applied,
        onShowRelated = { related.controller.show(post) },
        tagContent = {
            PostTagActionSection(
                draftQuery = state.query.draft,
                loading = actionPost.resolving && !post.hasActionableTags(),
                post = post,
                onAddIncludeTerm = { term ->
                    onAction(SearchAction.AddPostIncludeTerm(post, term))
                    true
                },
                onAddExcludeTerm = { term ->
                    onAction(SearchAction.AddPostExcludeTerm(post, term))
                    true
                },
                onRemoveIncludeTerm = { term -> onAction(SearchAction.RemoveIncludeTerm(term)) },
                onRemoveExcludeTerm = { term -> onAction(SearchAction.RemoveExcludeTerm(term)) },
                onFavoriteTagLongPress = { source, tag -> onAddFavoriteTag(source, listOf(tag), null) },
                onSearch = {
                    actionPost.dismiss()
                    onAction(SearchAction.SettleSearch)
                },
            )
        },
    )
}

@Stable
private class SearchActionPostState {
    var post by mutableStateOf<Post?>(null)
        private set
    var resolving by mutableStateOf(false)
        private set

    fun open(
        requested: Post,
        results: List<Post>,
        scope: CoroutineScope,
        resolvePostById: suspend (PostId) -> Post?,
    ) {
        val displayPost = results.firstOrNull { candidate -> candidate.id == requested.id } ?: requested
        post = displayPost
        resolving = false
        if (displayPost.hasActionableTags()) return
        resolving = true
        scope.launch {
            val resolved = runCatchingPreservingCancellation { resolvePostById(requested.id) }.getOrNull()
            if (post?.id == requested.id) {
                post = resolved ?: displayPost
                resolving = false
            }
        }
    }

    fun dismiss() {
        post = null
        resolving = false
    }
}

@Composable
private fun rememberFavoriteTagSections(
    state: SearchUiState,
    favoriteTags: List<FavoriteTagEntry>,
): List<FavoriteTagSection> {
    return remember(state.query.draft.mode, favoriteTags, state.query.availableSources) {
        favoriteTagSections(
            mode = state.query.draft.mode,
            favoriteTags = favoriteTags,
            sourceDisplayOrder = state.query.availableSources,
        )
    }
}

@Composable
private fun SearchFavoriteTags(
    state: SearchUiState,
    favoriteTags: List<FavoriteTagEntry>,
    onAction: (SearchAction) -> Unit,
    onRemoveFavoriteTag: (SourceKey, List<String>) -> Unit,
    onRenameFavoriteTag: (SourceKey, List<String>, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sections = rememberFavoriteTagSections(state, favoriteTags)
    var renaming by remember { mutableStateOf<FavoriteTagEntry?>(null) }
    val emptyMessage = remember(state.query.draft.mode) {
        when (val mode = state.query.draft.mode) {
            is QueryMode.Source -> "No saved tags for ${mode.source.displayName()} yet."
            QueryMode.Unified -> "No saved tags yet."
        }
    }
    FavoriteTagSheet(
        sections = sections,
        emptyMessage = emptyMessage,
        onAddTag = { entry ->
            val terms = entry.terms
            onAction(terms.singleOrNull()?.let(SearchAction::AddIncludeTerm) ?: SearchAction.AddSavedTagGroup(terms))
        },
        onRemoveTag = onRemoveFavoriteTag,
        onRenameTag = { entry -> renaming = entry },
        onDismiss = onDismiss,
    )
    renaming?.let { entry ->
        OrGroupNameDialog(entry, onDismiss = { renaming = null }) { name ->
            onRenameFavoriteTag(entry.source, entry.tags, name)
            renaming = null
        }
    }
}

private fun Post.hasActionableTags(): Boolean {
    return canonicalTags.any { tag -> tag.isNotBlank() } ||
        rawTags.any { tag -> tag.isNotBlank() }
}
