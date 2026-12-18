package com.theoriacodex.app.series

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.media.copyTextToClipboard
import com.theoriacodex.app.ui.components.EmptyState
import com.theoriacodex.app.ui.components.LoadingState
import com.theoriacodex.app.ui.components.LocalPostMenuActions
import com.theoriacodex.app.ui.components.rememberQuickReturn
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.app.ui.undo.UndoAnchor
import com.theoriacodex.app.ui.undo.UndoLeaveEffect
import com.theoriacodex.app.ui.undo.UndoOffer
import com.theoriacodex.app.ui.undo.UndoPill
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.title
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

@Composable
fun SeriesPageScreen(
    viewModel: SeriesPageViewModel,
    onBack: () -> Unit,
    onOpenEntry: (String) -> Unit,
    onOpenExtensions: () -> Unit,
    switchSource: SwitchSourceViewModel,
    onOpenSeries: (SeriesId) -> Unit,
    onSwitched: (SeriesId) -> Unit,
    modifier: Modifier = Modifier,
    onSearchGenre: ((String) -> Unit)? = null,
    onFindArt: ((String) -> Unit)? = null,
    sharedFocus: SharedEntryFocus? = null,
    onConsumeSharedFocus: () -> Unit = {},
    onOpenSharedEntry: (suspend (entryAddress: String, focus: SharedEntryFocus) -> SharedEntryOpened)? = null,
    onShareSeries: (() -> Unit)? = null,
    onShareEntry: ((StoredSeriesEntry) -> Unit)? = null,
    missingExtension: MissingExtensionHost? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val postActions = LocalPostMenuActions.current
    val undoAnchor = remember(state.stored?.series?.id) { UndoAnchor(SERIES_UNDO_SCOPE, state.stored?.series?.id?.toString()) }
    val offerBulkUndo = rememberBulkReadUndo(undoAnchor, viewModel)
    val toggleFollowed = rememberFollowToggle(viewModel)
    val listState = rememberLoadedListState(loaded = state.stored != null)
    var topBarVisible by rememberSaveable { mutableStateOf(true) }
    var optionsSheetOpen by rememberSaveable { mutableStateOf(false) }
    var coverLightboxOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listState) { snapshotFlow { !listState.canScrollBackward }.collectLatest { atTop -> if (atTop) topBarVisible = true } }
    val quickReturn = rememberQuickReturn { revealed -> topBarVisible = revealed }
    var missingSheetOpen by rememberSaveable { mutableStateOf(false) }
    val sharing = rememberSharedEntryActions(sharedFocus, onConsumeSharedFocus, onOpenSharedEntry, onOpenEntry)

    Box(modifier.fillMaxSize().nestedScroll(quickReturn)) {
        SeriesPageBody(
            state = state,
            listState = listState,
            viewModel = viewModel,
            onToggleFollowed = toggleFollowed,
            onOpenInBrowser = { state.webUrl?.let(postActions.openInBrowser) },
            onShare = onShareSeries ?: state.webUrl?.let { url -> { postActions.share(url) } },
            onOpenCover = { coverLightboxOpen = true },
            onCopyTitle = { copySeriesTitle(context, it) },
            onSearchGenre = onSearchGenre,
            onOpenEntry = onOpenEntry,
            onMarkPreviousRead = { viewModel.markPreviousRead(it, offerBulkUndo) },
            onOpenExtensions = onOpenExtensions,
            onOpenChapterOptions = { optionsSheetOpen = true },
            onClearQuery = { viewModel.setChapterQuery("") },
            onClearChapterFilters = { viewModel.resetChapterOptions(); viewModel.setChapterQuery("") },
            extras = PageExtras(sharing, sharedEntryShown(state, sharedFocus), onShareEntry, rememberSearchOthers(state, switchSource), missingExtension?.let { { missingSheetOpen = true } }),
        )
        SeriesPageTopBar(
            state = state,
            visible = topBarVisible,
            listState = listState,
            searchOpen = viewModel.chapterSearchOpen,
            searchQuery = viewModel.chapterSearchInput,
            canDownload = viewModel.canDownload,
            switchSource = switchSource,
            onBack = onBack,
            onOpenSearch = { viewModel.openChapterSearch(); topBarVisible = true },
            onCloseSearch = viewModel::closeChapterSearch,
            onQueryChange = viewModel::setChapterQuery,
            onRefresh = { viewModel.refresh() },
            onMarkAllRead = { viewModel.markAllRead(it, offerBulkUndo) },
            onDownload = viewModel::download,
            onDeleteDownloads = viewModel::deleteDownloads,
            onDownloadNewChapters = viewModel::setDownloadNewChapters,
            onFindArt = onFindArt,
            onOpenShelves = viewModel::openShelves,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        UndoPill(undoAnchor, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp, vertical = 16.dp))
        SeriesPageOverlays(state, viewModel, switchSource, optionsSheetOpen, coverLightboxOpen, { optionsSheetOpen = false }, { coverLightboxOpen = false }, onOpenSeries, onSwitched)
        MissingExtensionOverlay(state, missingExtension, switchSource, missingSheetOpen) { missingSheetOpen = false }
    }
}

@Composable
private fun MissingExtensionOverlay(state: SeriesPageState, host: MissingExtensionHost?, switchSource: SwitchSourceViewModel, open: Boolean, onDismiss: () -> Unit) {
    val sourceLoaded = state.source != null
    LaunchedEffect(sourceLoaded) { if (sourceLoaded) onDismiss() }
    val series = state.stored?.series
    if (!open || host == null || series == null) return
    val extensions = viewModel(key = MISSING_EXTENSION_KEY) { host.extensions() }
    SingleSeriesMissingExtensionsSheet(
        series = series,
        extensions = extensions,
        switchSource = switchSource,
        onOpenRepos = { onDismiss(); host.onOpenRepos() },
        onOpenExtension = { id -> onDismiss(); host.onOpenExtension(id) },
        onDismiss = onDismiss,
    )
}

@Composable
private fun rememberLoadedListState(loaded: Boolean): LazyListState {
    val listState = rememberLazyListState()
    val restore = remember { mutableStateOf((listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset).takeUnless { (index, offset) -> loaded || index == 0 && offset == 0 }) }
    if (loaded) {
        SideEffect {
            restore.value?.let { (index, offset) -> listState.requestScrollToItem(index, offset) }
            restore.value = null
        }
    }
    return listState
}

@Composable
private fun ScrollToSharedEntry(listState: LazyListState, focus: SharedEntryFocus?, address: String?, index: Int?) {
    var scrolled by rememberSaveable(focus) { mutableStateOf(false) }
    LaunchedEffect(focus, address, index) {
        if (scrolled || address == null || index == null) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > index }
        if (listState.layoutInfo.visibleItemsInfo.none { it.key == address }) listState.scrollToItem((index - 1).coerceAtLeast(0))
        scrolled = true
    }
}

private class PageExtras(
    val sharing: SharedEntryActions,
    val shared: SharedEntryShown?,
    val onShareEntry: ((StoredSeriesEntry) -> Unit)?,
    val onSearchOthers: (() -> Unit)?,
    val onGetExtension: (() -> Unit)?,
)

@Composable
private fun rememberSearchOthers(state: SeriesPageState, switchSource: SwitchSourceViewModel): (() -> Unit)? {
    val canSearch = switchSource.state.collectAsStateWithLifecycle().value.others.isNotEmpty()
    return state.stored?.series?.title?.takeIf { canSearch }?.let { title -> { switchSource.open(title) } }
}

private fun sharedRowIndex(state: SeriesPageState, shared: SharedEntryShown?): Int? {
    if (shared !is SharedEntryShown.Visible || !state.canOpen(shared.entry.entry.address)) return null
    val position = state.visibleEntries.indexOfFirst { it.entry.address == shared.entry.entry.address }
    if (position < 0) return null
    val header = if (state.stored == null) 0 else 2 + (if (state.continueWith != null) 1 else 0)
    val status = if (state.sourceMissing || state.failure != null) 1 else 0
    return header + status + CHAPTER_LIST_HEADER_ITEMS + position
}

@Composable
private fun rememberBulkReadUndo(anchor: UndoAnchor, viewModel: SeriesPageViewModel): (BulkReadUndo) -> Unit {
    val undoSlot = LocalUndoSlot.current
    val mounted = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) {
        mounted[0] = true
        onDispose { mounted[0] = false }
    }
    UndoLeaveEffect(SERIES_UNDO_SCOPE)
    return { snapshot ->
        if (mounted[0]) {
            undoSlot.offer(undoSlot.scope, UndoOffer(snapshot.label, anchor) { viewModel.undoBulkRead(snapshot) })
        }
    }
}

private fun copySeriesTitle(context: android.content.Context, title: String) {
    if (copyTextToClipboard(context, "series_title", title)) {
        Toast.makeText(context, "Title copied", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun rememberFollowToggle(viewModel: SeriesPageViewModel): () -> Unit {
    val context = LocalContext.current
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return {
        viewModel.toggleFollowed {
            val permission = Manifest.permission.POST_NOTIFICATIONS
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) askToNotify.launch(permission)
        }
    }
}

@Composable
private fun SeriesPageOverlays(
    state: SeriesPageState,
    viewModel: SeriesPageViewModel,
    switchSource: SwitchSourceViewModel,
    optionsSheetOpen: Boolean,
    coverLightboxOpen: Boolean,
    onDismissOptions: () -> Unit,
    onDismissCover: () -> Unit,
    onOpenSeries: (SeriesId) -> Unit,
    onSwitched: (SeriesId) -> Unit,
) {
    if (optionsSheetOpen) {
        ChapterOptionsSheet(
            sort = state.chapterSort,
            descending = state.sortDescending,
            filter = state.chapterFilter,
            canDownload = viewModel.canDownload,
            words = state.kind.words,
            hasActiveOptions = state.hasActiveChapterOptions,
            onSelectSort = viewModel::setChapterSort,
            onSelectFilter = viewModel::setChapterFilter,
            groups = state.groupChoices(viewModel::setPreferredGroup),
            onReset = viewModel::resetChapterOptions,
            onDismiss = onDismissOptions,
        )
    }
    if (coverLightboxOpen) {
        state.stored?.series?.let { series ->
            CoverLightboxDialog(series, onDismiss = onDismissCover)
        }
    }
    if (viewModel.shelvesOpen) state.stored?.series?.id?.let { ShelfSheet(it, viewModel.shelves, onDismiss = viewModel::closeShelves) }
    SwitchSourceSheet(switchSource, onOpenSeries, onSwitched)
}

@Composable
private fun SeriesPageBody(
    state: SeriesPageState,
    listState: LazyListState,
    viewModel: SeriesPageViewModel,
    onToggleFollowed: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onShare: (() -> Unit)?,
    onOpenCover: () -> Unit,
    onCopyTitle: (String) -> Unit,
    onSearchGenre: ((String) -> Unit)?,
    onOpenEntry: (String) -> Unit,
    onMarkPreviousRead: (String) -> Unit,
    onOpenExtensions: () -> Unit,
    onOpenChapterOptions: () -> Unit,
    onClearQuery: () -> Unit,
    onClearChapterFilters: () -> Unit,
    extras: PageExtras,
) {
    ScrollToSharedEntry(listState, extras.sharing.focus, (extras.shared as? SharedEntryShown.Visible)?.entry?.entry?.address, sharedRowIndex(state, extras.shared))
    val pullState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = state.userRefreshing,
        onRefresh = { if (!state.sourceMissing) viewModel.refresh(userInitiated = true) },
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = state.userRefreshing,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = SERIES_TOP_BAR_HEIGHT),
            )
        },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = if (state.stored == null) SERIES_TOP_BAR_HEIGHT else 0.dp, bottom = 28.dp),
        ) {
            state.stored?.let { stored ->
                item("hero") {
                    SeriesHeroHeader(stored, state, onToggleFollowed, onOpenInBrowser, onShare, onOpenCover, onCopyTitle)
                }
                item("about") { SeriesAbout(stored.series, onSearchGenre.takeIf { state.source != null }) }
                state.continueWith?.let { entry ->
                    item("continue") {
                        ContinueReadingButton(
                            label = continueLabel(state.started, entry, state.kind),
                            enabled = state.canOpen(entry.entry.address),
                            onClick = { onOpenEntry(entry.entry.address) },
                        )
                    }
                }
            }
            statusRows(state, { viewModel.refresh() }, onOpenExtensions, extras)
            pendingSharedNotice(state, extras.sharing)
            chapterList(state, viewModel, onOpenEntry, onMarkPreviousRead, onOpenChapterOptions, onClearQuery, onClearChapterFilters, extras)
        }
    }
}

private fun LazyListScope.statusRows(
    state: SeriesPageState,
    onRefresh: () -> Unit,
    onOpenExtensions: () -> Unit,
    extras: PageExtras,
) {
    val failure = state.failure
    when {
        state.sourceMissing -> item("missing") { MissingSourceRow(onOpenExtensions, extras.onGetExtension, extras.onSearchOthers) }
        failure != null -> item("failure") {
            Column {
                SourceLoadFailure(
                    message = failure.message,
                    source = state.source?.key,
                    sourceName = state.sourceName,
                    onRetry = onRefresh.takeIf { failure.retryable },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    compact = state.entries.isNotEmpty(),
                )
                val searchOthers = extras.onSearchOthers
                if (state.entries.isEmpty() && searchOthers != null) {
                    TextButton(onClick = searchOthers, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(SEARCH_OTHER_SOURCES) }
                }
            }
        }
        state.refreshing && state.entries.isEmpty() -> item("loading") { LoadingState() }
        state.entries.isEmpty() -> item("empty") { EmptyState(state.kind.words.none) }
    }
}

private fun LazyListScope.chapterList(
    state: SeriesPageState,
    viewModel: SeriesPageViewModel,
    onOpenEntry: (String) -> Unit,
    onMarkPreviousRead: (String) -> Unit,
    onOpenChapterOptions: () -> Unit,
    onClearQuery: () -> Unit,
    onClearChapterFilters: () -> Unit,
    extras: PageExtras,
) {
    if (state.entries.isEmpty()) return
    val downloads = viewModel.canDownload
    item("chapters") {
        ChapterListHeader(
            words = state.kind.words,
            totalCount = state.positions.shown(state.entries.filter(state.seasons::holds)).size,
            visibleCount = state.visibleEntries.size,
            filterActive = state.hasActiveChapterOptions,
            onOpenOptions = onOpenChapterOptions,
            seasons = state.seasons,
            onSelectSeason = viewModel::selectSeason,
        )
    }
    item("active-chapter-pills") {
        ActiveChapterOptionPills(
            state = state,
            onClearFilter = { viewModel.setChapterFilter(ChapterFilter.ALL) },
            onClearSort = viewModel::resetChapterSort,
            onClearQuery = onClearQuery,
        )
    }
    sharedNotice(state, extras)
    if (state.visibleEntries.isEmpty()) {
        item("filtered-empty") { EmptyFilteredChapters(state.kind.words, onClearChapterFilters) }
        return
    }
    val highlighted = extras.shared as? SharedEntryShown.Visible
    items(state.visibleEntries, key = { it.entry.address }) { entry ->
        val address = entry.entry.address
        val shared = highlighted?.takeIf { it.entry.entry.address == address }
        val download = state.downloads[address]
        val canDownloadEntry = downloads && (download != null || !state.sourceMissing)
        EntryRow(
            entry = entry,
            kind = state.kind,
            enabled = state.canOpen(address),
            hasPreviousUnread = state.positions.hasPreviousUnread(address),
            download = download,
            canToggleDownload = canDownloadEntry,
            onClick = { if (shared != null) extras.sharing.open(address) else onOpenEntry(address) },
            onSetRead = { read -> viewModel.setEntryRead(address, read) },
            onMarkPreviousRead = { onMarkPreviousRead(address) },
            onToggleDownload = { viewModel.toggleDownload(address) },
            sharedLabel = shared?.label,
            onShare = extras.onShareEntry?.let { share -> { share(entry) } },
            onDismissShared = shared?.let { extras.sharing::onDismiss },
        )
    }
}

private fun LazyListScope.sharedNotice(state: SeriesPageState, extras: PageExtras) {
    when (val shared = extras.shared) {
        is SharedEntryShown.Hidden -> item("shared-entry") {
            val address = shared.entry.entry.address
            SharedEntryNotice("${shared.label} · ${shared.entry.entry.title}", extras.sharing::onDismiss, { extras.sharing.open(address) }.takeIf { state.canOpen(address) })
        }
        SharedEntryShown.NotFound -> item("shared-entry") {
            SharedEntryNotice("Shared ${state.kind.words.one} wasn't found in this source", extras.sharing::onDismiss)
        }
        is SharedEntryShown.Visible, null -> Unit
    }
}

private fun LazyListScope.pendingSharedNotice(state: SeriesPageState, sharing: SharedEntryActions) {
    val focus = sharing.focus?.takeIf { it.hasTarget && state.entries.isEmpty() && !state.refreshing } ?: return
    item("shared-pending") { SharedEntryNotice(pendingSharedLabel(state.kind, focus), sharing::onDismiss) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MissingSourceRow(onOpenExtensions: () -> Unit, onGetExtension: (() -> Unit)?, onSearchOthers: (() -> Unit)?) {
    FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text("Extension unavailable", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onGetExtension != null) TextButton(onClick = onGetExtension) { Text("Get extension") } else TextButton(onClick = onOpenExtensions) { Text(EXTENSIONS_TITLE) }
        if (onSearchOthers != null) TextButton(onClick = onSearchOthers) { Text(SEARCH_OTHER_SOURCES) }
    }
}

private const val SERIES_UNDO_SCOPE = "series-page"
internal const val SEARCH_OTHER_SOURCES = "Search other sources"
private const val MISSING_EXTENSION_KEY = "series-missing-extension"
private const val CHAPTER_LIST_HEADER_ITEMS = 2
