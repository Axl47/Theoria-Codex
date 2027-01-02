package com.theoriacodex.app.series

import com.theoriacodex.app.ui.onTop
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.visitStart
import com.theoriacodex.app.ui.rememberVisitOwner
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.ui.backstack.BackStackEntry
import com.theoriacodex.app.ui.LeaveWhenOnTop
import com.theoriacodex.app.ui.LocalTabShown
import com.theoriacodex.domain.series.SeriesEntry
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.theoriacodex.app.checks.engageSeries
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.di.SeriesDependencies
import com.theoriacodex.app.ui.ReportLaunchContent
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.findArt
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.app.ui.launchViewer
import com.theoriacodex.app.ui.openExtensionsPage
import com.theoriacodex.app.ui.openSettings
import com.theoriacodex.app.ui.replaceSeriesPage
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.seriesKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

private const val OPENED_FROM_LINK = "Progress unchanged"

internal class SeriesSearchRequests {
    private val mutablePending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = mutablePending.asStateFlow()

    fun request(title: String) {
        mutablePending.value = title
    }

    fun consume(title: String) {
        if (mutablePending.value == title) mutablePending.value = null
    }
}

internal val LocalSeriesSearch = staticCompositionLocalOf { SeriesSearchRequests() }

@Composable
internal fun SeriesTabDestination(shell: TheoriaShell) {
    val series = shell.container.series
    if (series == null) return ReportLaunchContent(TopLevelDestination.Series)
    val viewModel = viewModel {
        SeriesTabViewModel(
            series.repository,
            series.sources,
            series.extensions.revision,
            createSavedStateHandle(),
            SharedPreferencesSeriesLibraryPreferences(shell.appContext),
            series.downloads.downloadedCounts(),
            download = { id, choice -> series.downloads.download(id, choice) },
            shelves = series.shelves,
            handover = series.sourceResults,
            downloadQueue = series.downloadQueue,
        ) { only, onProgress -> series.checkFollowed(only = only, onProgress = onProgress) }
    }
    val tabShown = LocalTabShown.current
    LaunchedEffect(viewModel, tabShown) { viewModel.followShown(snapshotFlow(tabShown)) }
    val searchRequests = LocalSeriesSearch.current
    val pendingSearch by searchRequests.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingSearch) {
        pendingSearch?.let { title ->
            searchRequests.consume(title)
            viewModel.chooseView(SeriesView.BROWSE)
            viewModel.chooseKind(null)
            viewModel.search(title)
        }
    }
    val settings by shell.data.settingsRepository.observeSettings().collectAsStateWithLifecycle(initialValue = null)
    val alerts by series.extensionAlerts.collectAsStateWithLifecycle()
    val onHome = { shell.backStack.current.screen == AppScreen.Home }
    SeriesTabScreen(
        viewModel,
        onOpenSeries = { id -> if (onHome()) shell.backStack.push(AppScreen.Series(id)) },
        onOpenSource = { key, search -> if (onHome()) shell.backStack.push(AppScreen.SeriesSourceResults(key, search = search)) },
        onOpenExtensions = shell::openExtensions,
        onOpenSettings = { shell.openSettings() },
        extensionAlerts = alerts,
        oldSearchBar = settings?.oldSearchBar == true,
        snackbar = shell.snackbarHostState,
        switchSource = shell.switchSources(series),
    )
}

@Composable
internal fun ExtensionsDestination(shell: TheoriaShell, entry: BackStackEntry, screen: AppScreen.Extensions) {
    val series = shell.container.series ?: return
    val viewModel = viewModel(rememberVisitOwner(entry)) {
        val visit = entry.visitStart.screen as AppScreen.Extensions
        ExtensionsViewModel(series.extensions, series.repos, initialRepoUrl = visit.addRepo, savedState = createSavedStateHandle())
    }
    val missing = remember(series, entry.id) {
        MissingExtensionsActions(
            missing = { MissingSeriesViewModel(series.repository, series.sources, series.extensions.revision) },
            switchSource = shell.switchSources(series),
            onOpenSeries = { id -> shell.backStack.onTop(entry) { push(AppScreen.Series(id)) } },
        )
    }
    ExtensionsScreen(
        viewModel,
        onBack = { shell.backStack.onTop(entry) { pop() } },
        page = ExtensionsPage(screen.page, screen.extension),
        onOpen = { page -> shell.backStack.onTop(entry) { openExtensionsPage(page.subpage, page.extension) } },
        onTop = shell.backStack.current.id == entry.id,
        gone = { LeaveMissingExtension(shell.backStack, entry) },
        missing = missing,
        onShareRepo = shell::shareRepo,
    )
}

@Composable
private fun LeaveMissingExtension(stack: AppBackStack, entry: BackStackEntry) {
    LaunchedEffect(stack.current.id) {
        if (stack.current.id != entry.id) return@LaunchedEffect
        if (entry.below?.screen is AppScreen.Extensions) stack.pop() else stack.replaceTop(AppScreen.Extensions())
    }
}

private fun TheoriaShell.switchSourceViewModel(
    series: SeriesDependencies,
    id: SeriesId,
    includeOrigin: Flow<Boolean> = flowOf(false),
    switch: suspend (SeriesSource, Series) -> Boolean,
) = SwitchSourceViewModel(
    id, series.sources, series.extensions.revision, store = { series.repository.store(it) }, choices = data.uiRestoreRepository, switch = switch,
    includeOrigin = includeOrigin,
)

private fun TheoriaShell.switchSources(series: SeriesDependencies): (SeriesId) -> SwitchSourceViewModel =
    { id -> switchSourceViewModel(series, id) { source, to -> series.switchSource(id, source, to) } }

internal fun TheoriaShell.openExtensions(page: ExtensionsSubpage? = null, extension: String? = null) {
    backStack.openExtensionsPage(page, extension)
}

@Composable
private fun seriesPageViewModel(shell: TheoriaShell, series: SeriesDependencies, id: SeriesId, link: SeriesPageLink?): SeriesPageViewModel {
    val chapterPreferences = remember(shell.appContext) { SharedPreferencesSeriesChapterPreferences(shell.appContext) }
    return viewModel {
        SeriesPageViewModel(
            id = id,
            repository = series.repository,
            loadSource = series.source,
            sourcesChanged = series.extensions.revision,
            downloads = series.downloads,
            chapterPreferences = chapterPreferences,
            link = link,
            shelves = series.shelves,
            savedState = createSavedStateHandle(),
            loadedSources = series.loadedSources,
        )
    }
}

@Composable
internal fun SeriesPageDestination(shell: TheoriaShell, entry: BackStackEntry, screen: AppScreen.Series) {
    val series = shell.container.series ?: return
    val id = screen.id
    val viewModel = seriesPageViewModel(shell, series, id, screen.link)
    val switchSource = viewModel {
        val refused = viewModel.state.map { it.addressRefused }.distinctUntilChanged()
        shell.switchSourceViewModel(series, id, includeOrigin = refused) { source, to -> viewModel.whileMoving { series.switchSource(id, source, to) } }
    }
    val onPage = { shell.backStack.current.id == entry.id }
    val openScope = rememberCoroutineScope()
    val opener = remember(openScope) {
        EntryOpener(openScope) { error ->
            val entry = id.source.seriesKind.words.one
            Diagnostics.report("series", "${id.source.id} $entry failed to open: ${failureKinds(error)}")
            shell.toast("Couldn't open this $entry")
        }
    }
    val openEntry: (String) -> Unit = { address -> opener.open { shell.openEntry(id, address, onPage) } }
    OpenLinkedEntry(entry, screen.entry, openEntry)
    val sharedFocus = remember(screen) { screen.sharedFocus }?.takeUnless { entry.marks.sharedFocusUsed }
    val carriedFocus = { sharedFocus?.entryNumber?.let { SharedEntryFocus(entryNumber = it) } }
    LaunchedEffect(id) { shell.container.data.engageSeries(id) }
    SeriesPageScreen(
        viewModel = viewModel,
        onBack = { shell.backStack.pop() },
        onOpenExtensions = shell::openExtensions,
        switchSource = switchSource,
        onOpenSeries = { opened -> shell.backStack.push(AppScreen.Series(opened, shared = carriedFocus())) },
        onSwitched = { moved -> shell.backStack.replaceSeriesPage(entry, moved, carriedFocus()) },
        onOpenEntry = openEntry,
        onFindArt = shell::findArt,
        onSearchGenre = { genre -> if (onPage()) shell.backStack.push(AppScreen.SeriesSourceResults(id.source, genre = genre)) },
        sharedFocus = sharedFocus,
        onConsumeSharedFocus = {
            opener.dismissShared()
            entry.marks = entry.marks.copy(sharedFocusUsed = true)
        },
        onOpenSharedEntry = { address, focus -> opener.openShared { shell.openSharedEntry(id, address, focus, onPage) } ?: SharedEntryOpened.NOT_OPENED },
        onShareSeries = { shell.shareSeries(viewModel.share()) },
        onShareEntry = { shared -> shell.shareSeries(viewModel.share(shared.entry)) },
        missingExtension = remember(series) { shell.missingExtensionHost(series) },
    )
}

@Composable
internal fun SeriesSourceResultsDestination(shell: TheoriaShell, entry: BackStackEntry, screen: AppScreen.SeriesSourceResults) {
    val series = shell.container.series ?: return
    val viewModel = viewModel {
        SeriesSourceResultsViewModel(
            screen.source, screen.genre, series.repository, series.sources, series.extensions.revision, screen.search, series.sourceResults,
        )
    }
    val settings by shell.data.settingsRepository.observeSettings().collectAsStateWithLifecycle(initialValue = null)
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state.sourceGone) LeaveWhenOnTop(shell, entry)
    val onResults = { shell.backStack.current.id == entry.id }
    SeriesSourceResultsScreen(
        viewModel,
        onBack = { if (onResults()) shell.backStack.pop() },
        onOpenSeries = { opened -> if (onResults()) shell.backStack.push(AppScreen.Series(opened)) },
        oldSearchBar = settings?.oldSearchBar == true,
    )
}

private suspend fun TheoriaShell.openEntry(id: SeriesId, address: String, canNavigate: () -> Boolean) {
    val session = seriesReader?.session(id, address) ?: return
    currentCoroutineContext().ensureActive()
    data.engageSeries(id)
    launchViewer(session, singleTop = true, canNavigate = canNavigate)
}

@Composable
private fun OpenLinkedEntry(entry: BackStackEntry, address: String?, openEntry: (String) -> Unit) {
    LaunchedEffect(entry) {
        if (address == null || entry.marks.linkedEntryOpened) return@LaunchedEffect
        entry.marks = entry.marks.copy(linkedEntryOpened = true)
        openEntry(address)
    }
}

private fun TheoriaShell.missingExtensionHost(series: SeriesDependencies) = MissingExtensionHost(
    extensions = { ExtensionsViewModel(series.extensions, series.repos) },
    onOpenRepos = { openExtensions(ExtensionsSubpage.REPOS) },
    onOpenExtension = { extension -> openExtensions(extension = extension) },
)

private fun SeriesPageViewModel.share(entry: SeriesEntry? = null): SeriesShare? =
    state.value.let { page -> page.stored?.series?.let { seriesShare(it, page.webUrl, entry) } }

internal class EntryOpener(private val scope: CoroutineScope, private val onFailure: (Throwable) -> Unit) {
    private var job: Job? = null
    private var sharedOpen = false

    fun open(block: suspend () -> Unit) {
        start(shared = false, block)
    }

    suspend fun <T : Any> openShared(block: suspend () -> T): T? = start(shared = true, block).await()

    fun dismissShared() {
        if (sharedOpen) job?.cancel()
    }

    private fun <T : Any> start(shared: Boolean, block: suspend () -> T): Deferred<T?> {
        job?.cancel()
        sharedOpen = shared
        return scope.async { runCatchingPreservingCancellation { block() }.onFailure(onFailure).getOrNull() }.also { job = it }
    }
}

private suspend fun TheoriaShell.openSharedEntry(
    id: SeriesId,
    address: String,
    focus: SharedEntryFocus,
    canNavigate: () -> Boolean,
): SharedEntryOpened {
    val start = sharedStart(focus, address)
    val session = seriesReader?.session(id, address, pageIndex = start.pageIndex, startPositionMs = start.positionMs, peekIfStarted = true) ?: return SharedEntryOpened.NOT_OPENED
    currentCoroutineContext().ensureActive()
    if (!launchViewer(session, singleTop = true, canNavigate = canNavigate)) return SharedEntryOpened.NOT_OPENED
    val peek = isSeriesPeekQueryHash(session.context.queryHash)
    if (peek) toast(OPENED_FROM_LINK)
    return if (peek) SharedEntryOpened.PEEK else SharedEntryOpened.TRACKED
}
