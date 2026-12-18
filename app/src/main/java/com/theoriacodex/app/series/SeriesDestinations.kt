package com.theoriacodex.app.series

import android.os.Bundle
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
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.navArgument
import com.theoriacodex.app.di.SeriesDependencies
import com.theoriacodex.app.ui.AppRoute
import com.theoriacodex.app.ui.ReportLaunchContent
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.findArt
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.app.ui.launchViewer
import com.theoriacodex.app.ui.openSettings
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesSource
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

private fun optionalArgument(name: String) = navArgument(name) {
    type = NavType.StringType
    nullable = true
    defaultValue = null
}

internal val extensionsArguments = listOf(optionalArgument("page"))

internal val sharedExtensionsArguments = listOf("page", "addRepo", "extension").map(::optionalArgument)

internal val seriesGenreArguments = listOf(
    navArgument("source") { type = NavType.StringType },
    optionalArgument("genre"),
    optionalArgument("query"),
)

internal val seriesArguments = listOf(
    navArgument("source") { type = NavType.StringType },
    navArgument("address") { type = NavType.StringType },
    optionalArgument("entry"),
)

internal val sharedSeriesArguments = seriesArguments +
    listOf("sharedEntry", "sharedNumber", "sharedPage", "sharedAt", "link", "sharedWeb").map(::optionalArgument)

private fun Bundle.pageLink(): SeriesPageLink? = getString("link")?.let { SeriesPageLink(getString("sharedWeb")) }

internal fun Bundle.sharedFocus(): SharedEntryFocus? = SharedEntryFocus(
    entryAddress = getString("sharedEntry"),
    entryNumber = getString("sharedNumber")?.toFloatOrNull(),
    page = getString("sharedPage")?.toIntOrNull(),
    positionSeconds = getString("sharedAt")?.toLongOrNull(),
).takeIf { it.hasTarget }

private const val ROUTE_ENTRY_OPENED = "routeEntryOpened"
internal const val ROUTE_SHARED_CONSUMED = "routeSharedConsumed"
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
    val content by viewModel.content.collectAsStateWithLifecycle()
    val alerts by series.extensionAlerts.collectAsStateWithLifecycle()
    ReportLaunchContent(TopLevelDestination.Series, drawn = content.firstContentDrawn)
    SeriesTabScreen(
        viewModel,
        onOpenSeries = { id -> shell.navController.navigate(AppRoute.series(id)) },
        onOpenSource = { key, search -> shell.navController.navigate(AppRoute.seriesSource(key, search)) },
        onOpenExtensions = shell::openExtensions,
        onOpenSettings = { shell.openSettings() },
        extensionAlerts = alerts,
        oldSearchBar = settings?.oldSearchBar == true,
        snackbar = shell.snackbarHostState,
        switchSource = shell.switchSources(series),
    )
}

@Composable
internal fun ExtensionsDestination(shell: TheoriaShell, entry: NavBackStackEntry) {
    val series = shell.container.series ?: return
    val page = entry.arguments?.getString("page")?.let { name -> ExtensionsSubpage.entries.firstOrNull { it.name == name } }
    val addRepo = entry.arguments?.getString("addRepo")
    val extension = entry.arguments?.getString("extension")
    val viewModel = viewModel {
        ExtensionsViewModel(series.extensions, series.repos, page, initialRepoUrl = addRepo, entryExtension = extension, savedState = createSavedStateHandle())
    }
    val missing = remember(series) {
        MissingExtensionsActions(
            missing = { MissingSeriesViewModel(series.repository, series.sources, series.extensions.revision) },
            switchSource = shell.switchSources(series),
            onOpenSeries = { id -> shell.navController.navigate(AppRoute.series(id)) },
        )
    }
    ExtensionsScreen(
        viewModel,
        onBack = { shell.navController.popBackStack() },
        missing = missing,
        onShareRepo = shell::shareRepo,
    )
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
    navController.navigate(AppRoute.extensions(page, extension = extension)) { launchSingleTop = extension == null }
}

@Composable
private fun seriesPageViewModel(shell: TheoriaShell, series: SeriesDependencies, id: SeriesId, entry: NavBackStackEntry): SeriesPageViewModel {
    val chapterPreferences = remember(shell.appContext) { SharedPreferencesSeriesChapterPreferences(shell.appContext) }
    val link = remember(entry) { entry.arguments?.pageLink() }
    return viewModel {
        SeriesPageViewModel(
            id = id,
            repository = series.repository,
            loadSources = series.sources,
            sourcesChanged = series.extensions.revision,
            downloads = series.downloads,
            chapterPreferences = chapterPreferences,
            link = link,
            shelves = series.shelves,
            savedState = createSavedStateHandle(),
        )
    }
}

@Composable
internal fun SeriesPageDestination(shell: TheoriaShell, entry: NavBackStackEntry) {
    val series = shell.container.series ?: return
    val source = entry.arguments?.getString("source")?.let(SourceKey::parse) ?: return
    val id = SeriesId(source, entry.arguments?.getString("address") ?: return)
    val viewModel = seriesPageViewModel(shell, series, id, entry)
    val switchSource = viewModel {
        val refused = viewModel.state.map { it.addressRefused }.distinctUntilChanged()
        shell.switchSourceViewModel(series, id, includeOrigin = refused) { source, to -> viewModel.whileMoving { series.switchSource(id, source, to) } }
    }
    val onPage = { shell.navController.currentBackStackEntry?.id == entry.id }
    val openScope = rememberCoroutineScope()
    val opener = remember(openScope) { EntryOpener(openScope) }
    val openEntry: (String) -> Unit = { address -> opener.open { shell.openEntry(id, address, onPage) } }
    OpenRoutedEntry(entry, openEntry)
    val sharedConsumed by entry.savedStateHandle.getStateFlow(ROUTE_SHARED_CONSUMED, false).collectAsStateWithLifecycle()
    val sharedFocus = remember(entry) { entry.arguments?.sharedFocus() }?.takeUnless { sharedConsumed }
    val carriedFocus = { sharedFocus?.entryNumber?.let { SharedEntryFocus(entryNumber = it) } }
    LaunchedEffect(id) { shell.container.data.engageSeries(id) }
    SeriesPageScreen(
        viewModel = viewModel,
        onBack = { shell.navController.popBackStack() },
        onOpenExtensions = shell::openExtensions,
        switchSource = switchSource,
        onOpenSeries = { opened -> shell.navController.navigate(AppRoute.series(opened, shared = carriedFocus())) },
        onSwitched = { moved ->
            if (shell.navController.currentBackStackEntry == entry) {
                shell.navController.navigate(AppRoute.series(moved, shared = carriedFocus())) { popUpTo(entry.destination.id) { inclusive = true } }
            }
        },
        onOpenEntry = openEntry,
        onFindArt = shell::findArt,
        onSearchGenre = { genre -> if (onPage()) shell.navController.navigate(AppRoute.seriesGenre(id.source, genre)) },
        sharedFocus = sharedFocus,
        onConsumeSharedFocus = {
            opener.dismissShared()
            entry.savedStateHandle[ROUTE_SHARED_CONSUMED] = true
        },
        onOpenSharedEntry = { address, focus -> opener.openShared { shell.openSharedEntry(id, address, focus, onPage) } },
        onShareSeries = { shell.shareSeries(viewModel.share()) },
        onShareEntry = { shared -> shell.shareSeries(viewModel.share(shared.entry)) },
        missingExtension = remember(series) { shell.missingExtensionHost(series) },
    )
}

@Composable
internal fun SeriesGenreDestination(shell: TheoriaShell, entry: NavBackStackEntry) {
    val series = shell.container.series ?: return
    val source = entry.arguments?.getString("source")?.let(SourceKey::parse) ?: return
    val genre = entry.arguments?.getString("genre")
    val search = entry.arguments?.getString("query").orEmpty()
    val viewModel = viewModel {
        SeriesGenreViewModel(source, genre, series.repository, series.sources, series.extensions.revision, search, series.sourceResults)
    }
    val settings by shell.data.settingsRepository.observeSettings().collectAsStateWithLifecycle(initialValue = null)
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state.sourceGone) LeaveWhenOnTop(shell, entry)
    val onResults = { shell.navController.currentBackStackEntry?.id == entry.id }
    SeriesGenreScreen(
        viewModel,
        onBack = { if (onResults()) shell.navController.popBackStack() },
        onOpenSeries = { opened -> if (onResults()) shell.navController.navigate(AppRoute.series(opened)) },
        oldSearchBar = settings?.oldSearchBar == true,
    )
}

private suspend fun TheoriaShell.openEntry(id: SeriesId, address: String, canNavigate: () -> Boolean) {
    val session = seriesReader?.session(id, address) ?: return
    currentCoroutineContext().ensureActive()
    data.engageSeries(id)
    launchViewer(session, saveContext = false, singleTop = true, canNavigate = canNavigate)
}

@Composable
private fun OpenRoutedEntry(entry: NavBackStackEntry, openEntry: (String) -> Unit) {
    LaunchedEffect(entry) {
        val routed = entry.arguments?.getString("entry") ?: return@LaunchedEffect
        if (entry.savedStateHandle.get<Boolean>(ROUTE_ENTRY_OPENED) == true) return@LaunchedEffect
        entry.savedStateHandle[ROUTE_ENTRY_OPENED] = true
        openEntry(routed)
    }
}

private fun TheoriaShell.missingExtensionHost(series: SeriesDependencies) = MissingExtensionHost(
    extensions = { ExtensionsViewModel(series.extensions, series.repos) },
    onOpenRepos = { openExtensions(ExtensionsSubpage.REPOS) },
    onOpenExtension = { extension -> openExtensions(extension = extension) },
)

private fun SeriesPageViewModel.share(entry: SeriesEntry? = null): SeriesShare? =
    state.value.let { page -> page.stored?.series?.let { seriesShare(it, page.webUrl, entry) } }

internal class EntryOpener(private val scope: CoroutineScope) {
    private var job: Job? = null
    private var sharedOpen = false

    fun open(block: suspend () -> Unit) {
        start(shared = false, block)
    }

    suspend fun <T> openShared(block: suspend () -> T): T = start(shared = true, block).await()

    fun dismissShared() {
        if (sharedOpen) job?.cancel()
    }

    private fun <T> start(shared: Boolean, block: suspend () -> T): Deferred<T> {
        job?.cancel()
        sharedOpen = shared
        return scope.async { block() }.also { job = it }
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
    if (!launchViewer(session, saveContext = false, singleTop = true, canNavigate = canNavigate)) return SharedEntryOpened.NOT_OPENED
    val peek = isSeriesPeekQueryHash(session.context.queryHash)
    if (peek) toast(OPENED_FROM_LINK)
    return if (peek) SharedEntryOpened.PEEK else SharedEntryOpened.TRACKED
}

private val SeriesTabContent.firstContentDrawn: Boolean
    get() {
        val sources = sources
        val search = search
        return when {
            view == SeriesView.FOLLOWING -> following != null
            sources == null -> false
            search != null -> search.firstOrNull()?.listing !is SeriesListing.Loading
            else -> browse?.let { it.listing !is SeriesListing.Loading } ?: sources.isEmpty()
        }
    }
