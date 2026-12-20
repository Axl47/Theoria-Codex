package com.theoriacodex.app.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavBackStackEntry
import androidx.lifecycle.ViewModel
import androidx.navigation.compose.rememberNavController
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.codex.SavedSearchActions
import com.theoriacodex.app.codex.CodexCommandViewModel
import com.theoriacodex.app.codex.CodexSaveViewModel
import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.codex.CodexChosen
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.codex.transfer.CodexExportResult
import com.theoriacodex.app.codex.transfer.CodexImportViewModel
import com.theoriacodex.app.codex.CODEX_SHARE_MAX_BYTES
import com.theoriacodex.app.codex.transfer.ExportDocument
import com.theoriacodex.app.codex.transfer.readBoundedTextDocument
import com.theoriacodex.app.codex.transfer.saveExportToDownloads
import com.theoriacodex.app.codex.transfer.writeExportDocument
import com.theoriacodex.app.creator.CreatorFollowsViewModel
import com.theoriacodex.app.creator.CreatorProfileViewModel
import com.theoriacodex.app.creator.CreatorOpeningWorkflow
import com.theoriacodex.app.source.FileCopyLookup
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.media.PostDownloadItem
import com.theoriacodex.app.post.PostMutationViewModel
import com.theoriacodex.app.recents.RecentsClearWorkflow
import com.theoriacodex.app.recents.SavedSearchViewModel
import com.theoriacodex.app.recommend.ForYouDeckViewModel
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.search.SearchViewModel
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.codex.SearchSaveMemory
import com.theoriacodex.app.settings.SettingsAction
import com.theoriacodex.app.settings.SettingsViewModel
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.source.parseExternalCreatorDeepLink
import com.theoriacodex.app.TheoriaApplication
import com.theoriacodex.app.settings.SettingsDiagnosticsEntry
import com.theoriacodex.app.statistics.STATS_SHARE_MAX_BYTES
import com.theoriacodex.app.statistics.StatsShareFile
import com.theoriacodex.app.statistics.encodeStatsShare
import com.theoriacodex.app.statistics.parseStatsShare
import com.theoriacodex.app.statistics.statisticsPostKey
import com.theoriacodex.app.source.SharedPostFix
import com.theoriacodex.app.source.SiteChecks
import com.theoriacodex.app.network.AndroidBrowserCookieStore
import com.theoriacodex.app.source.sharedPostFix
import com.theoriacodex.app.source.parseExternalPostDeepLink
import com.theoriacodex.app.source.unaddedBooruPostHost
import com.theoriacodex.app.source.ExternalPostDeepLink
import com.theoriacodex.app.ui.components.FeedFabRestoreRegistry
import com.theoriacodex.app.ui.components.rememberFeedFabRestoreRegistry
import com.theoriacodex.app.ui.routes.CreatorProfileStateSaver
import com.theoriacodex.app.ui.routes.RouteOwnerSlot
import com.theoriacodex.app.series.SeriesReader
import com.theoriacodex.app.series.openShareLink
import com.theoriacodex.app.ui.routes.STATS_LIST_QUERY_HASH_PREFIX
import com.theoriacodex.app.ui.routes.ViewerRouteWorkflow
import com.theoriacodex.app.viewer.ViewerReturnTransition
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.ViewerViewModel
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.membersOf
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.RecentSearchKind
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Stable
internal class RouteOwners : ViewModel() {
    val home = SearchScope()
    private val branches = mutableMapOf<String, SearchScope>()
    val forYou = RouteOwnerSlot<ForYouDeckViewModel>()
    val creator = RouteOwnerSlot<CreatorProfileViewModel>()
    val viewer = RouteOwnerSlot<ViewerViewModel>()
    val searchSaves = SearchSaveMemory()

    fun searchFor(entry: NavBackStackEntry?): SearchScope {
        val id = entry?.searchOrigin ?: return home
        return branches.getOrPut(id) { SearchScope(id) }
    }

    fun publishSearch(scope: SearchScope, owner: SearchViewModel) {
        if (scope.current === owner) return
        scope.publish(owner)
        scope.id?.let { id -> owner.addCloseable(java.io.Closeable { branches.remove(id, scope) }) }
    }

    fun feeds(scope: SearchScope): List<ViewerFeedOwner> = listOfNotNull(scope.current, forYou.current, creator.current)

    fun feed(source: ViewerStreamSource, scope: SearchScope = home): ViewerFeedOwner? =
        feeds(scope).firstOrNull { it.streamSource == source }

    fun publishForYou(owner: ForYouDeckViewModel) = forYou.publish(owner)
}

@Stable
internal class HomeNavigation(
    val navController: NavHostController,
    homeTabRoute: MutableState<String>,
    val pagerState: PagerState,
    private val scope: CoroutineScope,
) {
    var homeTabRoute by homeTabRoute

    val currentRoute: String?
        get() = navController.currentBackStackEntry?.destination?.route

    fun showTab(destination: TopLevelDestination) {
        homeTabRoute = destination.route
        if (currentRoute == AppRoute.Home) scope.launch { pagerState.scrollToRoute(destination.route) }
    }

    fun goToTab(destination: TopLevelDestination) {
        if (currentRoute != AppRoute.Home && !navController.popBackStack(AppRoute.Home, inclusive = false)) {
            navController.navigate(AppRoute.Home) {
                popUpTo(navController.graph.findStartDestination().id)
                launchSingleTop = true
            }
        }
        showTab(destination)
    }
}

@Stable
internal class PendingCodexSave(val searchSaves: SearchSaveMemory) {
    var visible by mutableStateOf(false)
        private set
    var posts by mutableStateOf<List<Post>>(emptyList())
        private set
    var query by mutableStateOf<Query?>(null)
        private set
    var fromForYou by mutableStateOf(false)
        private set
    var excludedCodexIds by mutableStateOf<Set<String>>(emptySet())
        private set

    var onPick by mutableStateOf<CodexChosen?>(null)
        private set

    fun request(
        posts: List<Post>,
        fromForYou: Boolean = false,
        excludedCodexId: String? = null,
        searchQuery: Query? = null,
        onPick: CodexChosen? = null,
    ) {
        val uniquePosts = posts.distinctBy(Post::id)
        if (uniquePosts.isEmpty()) return
        this.posts = uniquePosts
        query = searchQuery
        this.fromForYou = fromForYou
        excludedCodexIds = setOfNotNull(excludedCodexId)
        this.onPick = onPick
        visible = true
    }

    fun clear() {
        visible = false
        posts = emptyList()
        query = null
        fromForYou = false
        excludedCodexIds = emptySet()
        onPick = null
    }
}

@Stable
internal class ShellOverlays {
    var showFollowedCreators by mutableStateOf(false)
    var showSavedSearchManagement by mutableStateOf(false)
    var codexActionTargetId by mutableStateOf<String?>(null)
    var codexActionPosts by mutableStateOf<State<List<Post>>?>(null)

    fun openCollectionActions(id: String) {
        when (id) {
            FOLLOWED_CODEX_ID -> showFollowedCreators = true
            SAVED_SEARCHES_CODEX_ID -> showSavedSearchManagement = true
            else -> openCodexActions(id, null)
        }
    }

    fun openCodexActions(id: String, displayed: State<List<Post>>?) {
        codexActionPosts = displayed
        codexActionTargetId = id
    }

    fun closeCodexActions() {
        codexActionTargetId = null
        codexActionPosts = null
    }
}

internal class ShellOwners(
    val savedSearches: SavedSearchViewModel,
    val codexCommands: CodexCommandViewModel,
    val postMutations: PostMutationViewModel,
    val codexSaves: CodexSaveViewModel,
    val settings: SettingsViewModel,
    val follows: CreatorFollowsViewModel,
    val codexImports: CodexImportViewModel,
    val siteChecks: SiteChecks,
)

@Composable
private fun rememberShellOwners(container: TheoriaAppContainer, appContext: Context): ShellOwners {
    val data = container.data
    val workflows = container.workflows
    val savedSearches = viewModel(key = "saved-searches") { SavedSearchViewModel(data.savedSearches) }
    val siteChecks = viewModel(key = "site-checks") {
        val app = appContext as? TheoriaApplication
        SiteChecks(
            AndroidBrowserCookieStore,
            shown = { target ->
                app?.challengeBrowsers?.showCheck(target?.url)
                app?.siteCookieBridge?.setCheckHost(target?.cookieHost)
            },
            targetFor = { siteCheckTarget(container, it) },
        )
    }
    val codexCommands = viewModel(key = "codex-command-owner") {
        CodexCommandViewModel(
            data.codexRepository, workflows.likesCodexSync::clearProfile, workflows.likesCodexSync::restoreClearedLikes,
            workflows.codexTransfer::reorderVisibleCodices, workflows.codexCleaning, removalScope = container.applicationScope,
        ) { codexId -> container.features.offlineMedia.remove(com.theoriacodex.app.media.codexOfflineOwner(codexId)) }
    }
    val postMutations = viewModel(key = "post-mutations") {
        PostMutationViewModel(data.settingsRepository, workflows.likesCodexSync::toggle)
    }
    val codexSaves = viewModel(key = "codex-save-owner") {
        CodexSaveViewModel(workflows.codexTransfer, data.codexRepository, data.statisticsRepository)
    }
    val settings = viewModel<SettingsViewModel>(key = "settings-route-owner", factory = settingsViewModelFactory(container))
    val follows = viewModel<CreatorFollowsViewModel>(
        key = "creator-follows",
        factory = CreatorFollowsViewModel.factory(data.settingsRepository, container.sources.registry),
    )
    val codexImports = viewModel(key = "codex-import-owner") {
        CodexImportViewModel(
            transfer = workflows.codexTransfer,
            readDocument = { document ->
                document.toUri().takeIf { it.scheme.equals("content", ignoreCase = true) }?.let { uri ->
                    readBoundedTextDocument(CODEX_SHARE_MAX_BYTES) { appContext.contentResolver.openInputStream(uri) }
                }
            },
            newTargetCodexId = { profileScopedCodexId(data.currentActiveRecommendationProfile().profileId) },
        )
    }
    return remember(savedSearches, codexCommands, postMutations, codexSaves, settings, follows, codexImports, siteChecks) {
        ShellOwners(savedSearches, codexCommands, postMutations, codexSaves, settings, follows, codexImports, siteChecks)
    }
}

@Stable
internal class TheoriaShell(
    val container: TheoriaAppContainer,
    val viewerSessions: ViewerSessionRetentionViewModel,
    val appShellOwner: AppShellViewModel,
    val appContext: Context,
    val scope: CoroutineScope,
    val snackbarHostState: SnackbarHostState,
    val feedFabRestoreRegistry: FeedFabRestoreRegistry,
    val transfers: LibraryTransferTools,
    val owners: ShellOwners,
    val codexImportLauncher: ActivityResultLauncher<Array<String>>,
    val routes: RouteOwners,
    val navigation: HomeNavigation,
    val pendingSave: PendingCodexSave,
    val overlays: ShellOverlays,
    savedSearches: State<List<SavedSearchEntry>>,
    likeTargets: State<Map<String, Map<PostId, Boolean>>>,
    pendingCreatorProfile: MutableState<CreatorProfile?>,
) {
    val data = container.data
    val sources = container.sources
    val features = container.features
    val updates = container.updates
    val workflows = container.workflows
    val navController get() = navigation.navController
    val currentSearch get() = routes.searchFor(navController.currentBackStackEntry)
    suspend fun awaitNavGraph() { navController.currentBackStackEntryFlow.first() }

    fun coversCollection(): Boolean = overlays.showFollowedCreators || overlays.showSavedSearchManagement ||
        overlays.codexActionTargetId != null || pendingSave.visible || transfers.showDownloads
    val viewerReturn = ViewerReturnTransition()

    fun flushPendingWrites() {
        container.applicationScope.launch {
            runCatchingPreservingCancellation {
                viewerRouteWorkflow.awaitRecordings()
                data.flushPendingWrites()
            }
        }
    }
    val savedSearches by savedSearches
    val likeTargets by likeTargets
    val pendingLikePostIds: Map<String, Set<PostId>> get() = likeTargets.mapValues { (_, targets) -> targets.keys }
    var pendingCreatorProfile by pendingCreatorProfile
    val creatorOpening = CreatorOpeningWorkflow(sources.registry)
    private val fileCopies = FileCopyLookup(sources.registry, data.fileMirrors::copiesOf)
    val savedSearchActions = SavedSearchActions(owners.savedSearches::rename, owners.savedSearches::remove, ::editSavedSearch, ::playSavedSearch)
    val recentsClearWorkflow = RecentsClearWorkflow(data.recentsRepository)
    val codexLane = codexLaneLauncher()
    val channelStart = SoleJob(scope)
    val seriesReader = container.series?.let(::SeriesReader)
    val viewerRouteWorkflow = ViewerRouteWorkflow(
        data = data,
        cacheScope = scope,
        sources = sources,
        feedOwner = { routes.feed(it) },
        offlineMedia = features.offlineMedia,
        series = seriesReader,
    )
    fun viewerWorkflowFor(search: SearchScope): ViewerRouteWorkflow =
        if (search === routes.home) viewerRouteWorkflow
        else viewerRouteWorkflow.withFeedOwner { source -> routes.feed(source, search) }

    val addFavoriteTags: (SourceKey, List<String>, String?) -> Unit = { source, tags, name ->
        owners.postMutations.favorite(owners.settings.state.value.activeProfile.profileId, source, tags, true, name)
    }
    val addFavoriteTag: (SourceKey, String) -> Unit = { source, tag -> addFavoriteTags(source, listOf(tag), null) }
    val renameFavoriteTags: (SourceKey, List<String>, String) -> Unit = { source, tags, name ->
        owners.postMutations.renameFavorite(owners.settings.state.value.activeProfile.profileId, source, tags, name)
    }
    val removeFavoriteTags: (SourceKey, List<String>) -> Unit = { source, tags ->
        owners.postMutations.favorite(owners.settings.state.value.activeProfile.profileId, source, tags, false)
    }

    fun toast(message: String) {
        Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show()
    }

    fun recordPostUrlCopy() {
        val profileId = owners.settings.state.value.activeProfile.profileId
        scope.launch {
            runCatchingPreservingCancellation { data.statisticsRepository.recordPostUrlCopy(profileId) }
        }
    }

    fun requestSaveToCodex(post: Post, fromForYou: Boolean = false, searchQuery: Query? = null) {
        pendingSave.request(listOf(post), fromForYou, searchQuery = searchQuery)
    }

    fun requestSaveToDevice(post: Post) {
        val origin = if (navigation.currentRoute == AppRoute.CreatorProfile) {
            "Creator profile"
        } else when (navigation.homeTabRoute) {
            TopLevelDestination.ForYou.route -> "For You"
            TopLevelDestination.Library.route -> "Library"
            else -> "Search"
        }
        transfers.downloads.submitPosts(listOf(post), originLabel = origin)
        transfers.showDownloads = true
    }

    suspend fun openCreatorProfile(creator: CreatorProfile) {
        val origin = navController.currentBackStackEntry
        val shown = routes.creator.current?.state?.value
        val shownKeys = shown?.members.orEmpty().ifEmpty { listOfNotNull(shown?.creator) }.map { it.followKey() }
        if (navigation.currentRoute == AppRoute.CreatorProfile && creator.followKey() in shownKeys) return
        val aliases = data.settingsRepository.observeSettings().first().creatorAliases
        if (navController.currentBackStackEntry !== origin) return
        pendingCreatorProfile = aliases.membersOf(creator).firstOrNull { it.followKey() == creator.followKey() } ?: creator
        val viewerSession = routes.viewer.current?.session?.value
        val viewerUsesCreatorFeed = viewerSession != null && ViewerStreamSource.CREATOR_PROFILE in
            listOf(viewerSession.context.streamSource, viewerSession.relatedBinding?.source)
        if (navigation.currentRoute == AppRoute.Viewer && viewerUsesCreatorFeed) {
            routes.viewer.current?.clearSession(retainPresentation = true)
            viewerSessions.clear()
            if (currentSearch === routes.home) features.search.setViewerLaunchContext(null)
            navController.popBackStack(AppRoute.Viewer, inclusive = true)
        }
        navController.navigate(AppRoute.CreatorProfile) {
            if (navigation.currentRoute == AppRoute.CreatorProfile) popUpTo(AppRoute.CreatorProfile) { inclusive = true }
        }
    }

    suspend fun openCreatorProfile(post: Post) {
        val origin = navController.currentBackStackEntry
        val outcome = creatorOpening.fromPost(post, sources.availableSources.value)
        if (navController.currentBackStackEntry !== origin) return
        outcome.resolvedPost?.let { currentSearch.dispatchOrQueue(SearchAction.RememberResolvedPost(it)) }
        val creator = outcome.creator
        if (creator == null) {
            toast("Creator profile unavailable")
            return
        }
        openCreatorProfile(creator)
        val resolvedPost = outcome.resolvedPost ?: post
        viewerSessions.update { session ->
            val index = session.posts.indexOfFirst { current -> current.id == resolvedPost.id }
            if (index < 0) session else session.copy(
                posts = session.posts.toMutableList().apply { this[index] = resolvedPost },
            )
        }
    }

    fun launchOpenCreator(creator: CreatorProfile) {
        scope.launch { openCreatorProfile(creator) }
    }

    fun launchOpenCreator(post: Post) {
        scope.launch { openCreatorProfile(post) }
    }

    fun toggleLikeAndSyncCodex(post: Post, onCommitted: (LikeToggleOutcome) -> Unit = {}) {
        val profile = owners.settings.state.value.activeProfile
        owners.postMutations.like(profile, post) { outcome ->
            if (owners.settings.state.value.activeProfile.profileId == profile.profileId) onCommitted(outcome)
        }
    }

    fun relatedLikeAction(related: RelatedPostsRouteController): (Post) -> Unit = { post ->
        toggleLikeAndSyncCodex(post) { outcome -> related.onLikeCommitted(post, outcome) }
    }

    fun feedLikeAction(source: ViewerStreamSource, search: SearchScope = currentSearch): (Post) -> Unit {
        val owner = routes.feed(source, search)
        val queryHash = owner?.viewerFeed?.queryHash
        return { post ->
            toggleLikeAndSyncCodex(post) { outcome ->
                if (owner != null && routes.feed(source, search) === owner && owner.viewerFeed.queryHash == queryHash) {
                    owner.related.onLikeCommitted(post, outcome)
                }
            }
        }
    }

    fun searchFromCodex(source: SourceKey, query: Query) {
        if (source !in sources.registry.availableSources()) {
            toast("${source.displayName()} source is unavailable")
            return
        }
        searchTags(query.effectiveIncludeTermGroups, query.excludeTerms, query.mode)
        val tags = query.effectiveIncludeTermGroups.map { group -> group.terms.joinToString(" or ") { it.value } } +
            query.excludeTerms.map { "-${it.value}" }
        toast("Searching ${source.displayName()} Codex tags: ${tags.joinToString(separator = ", ")}")
    }

    fun searchTags(includeTermGroups: List<SearchTermGroup>, excludeTerms: List<SearchTerm>, mode: QueryMode) {
        currentSearch.dispatchOrQueue(SearchAction.ApplyTagSearch(includeTermGroups, excludeTerms, mode))
        showSearch()
    }

    suspend fun downloadCodex(codexId: String) {
        val posts = data.codexRepository
            .observeCodexPosts(codexId, CodexSortMode.NEWEST_SAVED)
            .first()
        if (posts.isEmpty()) {
            toast("Codex has no posts to download")
            return
        }
        val name = data.codexRepository.observeCodices().first().firstOrNull { it.codexId == codexId }?.name
        transfers.downloads.submitPosts(posts, "Codex downloads", "Codex · ${name ?: "Collection"}")
        transfers.showDownloads = true
    }

    suspend fun shareCodex(codexId: String) {
        val export = workflows.codexTransfer.export(codexId)
        if (export !is CodexExportResult.Success) {
            toast(if (export is CodexExportResult.NotFound) "Codex not found" else "Could not export Codex")
            return
        }
        if (!shareExportDocument(export.payload, "application/json", "Share Codex")) toast("Could not export Codex")
    }

    suspend fun shareStats(file: StatsShareFile) {
        if (!shareExportDocument(statsDocument(file), "application/json", "Share stats")) toast("Could not share stats")
    }

    suspend fun downloadStats(file: StatsShareFile) = downloadExportDocument(statsDocument(file), "application/json")

    private fun statsDocument(file: StatsShareFile) =
        ExportDocument("Theoria stats", file.year?.let { "theoria-stats-$it.json" } ?: "theoria-stats.json", encodeStatsShare(file))

    suspend fun readStatsFile(document: String): StatsShareFile? {
        val file = runCatchingPreservingCancellation {
            readBoundedTextDocument(STATS_SHARE_MAX_BYTES) { appContext.contentResolver.openInputStream(document.toUri()) }
                ?.let { raw -> withContext(Dispatchers.Default) { parseStatsShare(raw) } }
        }.onFailure { Diagnostics.report("stats-share", "Could not read a stats file", it) }.getOrNull()
        if (file == null) toast("That isn't a Theoria stats file")
        return file
    }

    private suspend fun shareDiagnosticsReport(report: String) {
        if (!shareExportDocument(diagnosticsDocument(report), "text/plain", "Share diagnostics")) toast("Could not share the report")
    }

    private fun diagnosticsDocument(report: String) = ExportDocument("Theoria diagnostics", "theoria-diagnostics.txt", report)

    private suspend fun downloadExportDocument(document: ExportDocument, mimeType: String) {
        runCatchingPreservingCancellation { saveExportToDownloads(appContext.contentResolver, document, mimeType) }
            .onSuccess { toast("Saved to Downloads/TheoriaCodex") }
            .onFailure {
                Diagnostics.report("share", "Could not save a file to Downloads", it)
                toast("Could not save the file")
            }
    }

    private suspend fun shareExportDocument(document: ExportDocument, mimeType: String, chooserTitle: String): Boolean {
        val exportsDirectory = data.storageDirectory.resolve("exports")
        return runCatchingPreservingCancellation {
            val exportFile = writeExportDocument(exportsDirectory, document)
            val contentUri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", exportFile)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, document.title)
                clipData = ClipData.newRawUri(document.fileName, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, chooserTitle).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(chooser)
        }.onFailure { Diagnostics.report("share", "Could not open the share sheet", it) }.isSuccess
    }

    val diagnosticsEntry: SettingsDiagnosticsEntry? = (appContext as? TheoriaApplication)?.diagnosticReporter?.let { reporter ->
        SettingsDiagnosticsEntry(
            reporter::build, ::shareDiagnosticsReport,
            { report -> downloadExportDocument(diagnosticsDocument(report), "text/plain") }, reporter::clear,
        )
    }

    fun openOriginalPost(url: String) {
        val link = parseExternalPostDeepLink(url, container.customSites.sites.value)
        val adapter = link?.takeIf { it.source in sources.availableSources.value }
            ?.let { sources.registry.adapterFor(it.source) }
        if (link == null || adapter == null) {
            openInBrowser(appContext, url)
            return
        }
        scope.launch {
            val post = runCatchingPreservingCancellation {
                adapter.resolvePost(PostId(source = link.source, sourcePostId = link.postId))
            }.getOrNull()
            if (post == null) {
                openInBrowser(appContext, url)
            } else {
                openSinglePostViewer("${link.source.id.lowercase()}-deeplink:${link.postId}", link.initialMediaIndex) { post }
            }
        }
    }

    fun findOnOtherSites(post: Post): (() -> Unit)? = if (!fileCopies.canFind(post)) null else ({
        scope.launch {
            val copies = fileCopies.find(post) { toast("Searching other sites…") }
            if (copies.isEmpty()) toast("Not on your other sites")
            else openViewerSession("file-copies:${post.id.source.id}:${post.id.sourcePostId}", copies)
        }
    })

    suspend fun openExternalContent(uri: Uri) {
        val url = uri.toString()
        if (openShareLink(url)) return
        val customSites = container.customSites.sites.value
        val deepLink = parseExternalPostDeepLink(url, customSites)
        if (deepLink != null) {
            openExternalPost(deepLink)
            return
        }
        val creatorDeepLink = parseExternalCreatorDeepLink(url, customSites)
        if (creatorDeepLink == null) {
            val unaddedHost = unaddedBooruPostHost(url, customSites)
            if (unaddedHost != null) {
                container.customSites.requestSetup(unaddedHost, linkAfterSetup = url)
                owners.settings.onAction(SettingsAction.OpenCustomSites)
            } else {
                toast("Unsupported URL format")
            }
            return
        }
        val creator = creatorOpening.fromDeepLink(creatorDeepLink, sources.availableSources.value)
        if (creator == null) {
            toast("Could not open ${creatorDeepLink.sourceLabel} creator URL")
        } else {
            openCreatorProfile(creator)
        }
    }

    private suspend fun openExternalPost(deepLink: ExternalPostDeepLink) {
        val adapter = sources.registry.adapterFor(deepLink.source)
        if (adapter == null) {
            toast("${deepLink.sourceLabel} source is unavailable")
            return
        }
        val resolved = runCatchingPreservingCancellation {
            adapter.resolvePost(PostId(source = deepLink.source, sourcePostId = deepLink.postId))
        }.getOrElse { error ->
            toast(error.message ?: "Could not open ${deepLink.sourceLabel} URL")
            when (sharedPostFix(deepLink.source, error)) {
                SharedPostFix.ADD_KEY -> {
                    container.customSites.requestKeyEntry(deepLink.source.id)
                    owners.settings.onAction(SettingsAction.OpenCustomSites)
                }
                SharedPostFix.OPEN_SITES -> owners.settings.onAction(SettingsAction.OpenCustomSites)
                SharedPostFix.VERIFY -> owners.siteChecks.open(deepLink.source) { scope.launch { openExternalPost(deepLink) } }
                null -> Unit
            }
            return
        }
        if (resolved == null) {
            toast("${deepLink.sourceLabel} post was not found")
            return
        }
        data.fileMirrors.learn(listOf(resolved))
        val context = ViewerLaunchContext(
            queryHash = "${deepLink.source.id.lowercase()}-deeplink:${deepLink.postId}",
            startIndex = 0,
            streamSource = ViewerStreamSource.SEARCH,
            scrollOffsetHint = 0,
        )
        val session = ViewerSession(
            posts = listOf(resolved),
            context = context,
            liveSearchBinding = false,
            initialMediaIndices = mapOf(resolved.id to deepLink.initialMediaIndex),
            focusComment = deepLink.comment,
        )
        launchViewer(session, saveContext = true, singleTop = true)
    }

    fun showSearch(search: SearchScope = currentSearch) {
        if (currentSearch !== search) return
        if (search.id == null) navigation.goToTab(TopLevelDestination.Search)
        else if (navigation.currentRoute != AppRoute.BranchSearch) navController.popBackStack(AppRoute.BranchSearch, inclusive = false)
    }

    fun editSavedSearch(entry: SavedSearchEntry) {
        overlays.showSavedSearchManagement = false
        currentSearch.dispatchOrQueue(SearchAction.EditSavedSearch(entry.id, entry.search.query, entry.search.replayScope()))
        showSearch()
    }

    fun openHistoricalSearch(entry: RecentSearchEntry, play: Boolean = false, scope: SearchScope = currentSearch) {
        scope.dispatchOrQueue(SearchAction.ApplyHistoricalQuery(query = entry.query, sourceScope = entry.replayScope(), play = play))
        showSearch(scope)
    }

    fun playSavedSearch(entry: SavedSearchEntry, search: SearchScope = currentSearch) {
        overlays.showSavedSearchManagement = false
        openSearch(entry.search, play = true, scope = search)
    }

    private fun RecentSearchEntry.replayScope(): SearchSourceScope = when (kind) {
        RecentSearchKind.MULTI_SEARCH -> SearchSourceScope.fromSources(sources)
        RecentSearchKind.SOURCE,
        RecentSearchKind.UNIFIED,
        -> SearchSourceScope.fromQuery(query)
    }

    suspend fun openDownloadedPost(item: PostDownloadItem) {
        openSinglePostViewer("downloads:${item.id}", item.request.selectedMedia?.pageIndex ?: 0) {
            viewerRouteWorkflow.resolvePost(item.request.post.id, ViewerStreamSource.RECENTS)
        }
    }

    suspend fun openStatisticsPost(postId: PostId) {
        openSinglePostViewer("stats:${statisticsPostKey(postId)}") {
            data.codexRepository.getPost(postId) ?: viewerRouteWorkflow.resolvePost(postId, ViewerStreamSource.RECENTS)
        }
    }

    suspend fun openStatisticsPosts(postIds: List<PostId>, startIndex: Int) {
        val targetId = postIds.getOrNull(startIndex) ?: postIds.firstOrNull() ?: return
        val targetPost = data.codexRepository.getPost(targetId)
            ?: runCatchingPreservingCancellation { viewerRouteWorkflow.resolvePost(targetId, ViewerStreamSource.RECENTS) }.getOrNull()
        if (targetPost == null) {
            snackbarHostState.showSnackbar("This post could not be opened. Try again.")
            return
        }
        val posts = postIds.distinct().mapNotNull { id ->
            when {
                id == targetId -> targetPost
                else -> data.codexRepository.getPost(id) ?: viewerRouteWorkflow.sparseRemotePost(id)
            }
        }
        val selected = posts.indexOfFirst { it.id == targetId }.coerceAtLeast(0)
        openViewerSession("$STATS_LIST_QUERY_HASH_PREFIX${statisticsPostKey(targetId)}", posts, startIndex = selected)
    }

    suspend fun previewStatisticsPost(postId: PostId): Post? = runCatchingPreservingCancellation {
        data.codexRepository.getPost(postId) ?: viewerRouteWorkflow.resolvePostWithoutSaving(postId)
    }.getOrNull()

    suspend fun refreshStatisticsPost(postId: PostId): Post? = runCatchingPreservingCancellation {
        viewerRouteWorkflow.resolvePost(postId, ViewerStreamSource.RECENTS)
    }.getOrNull()

    suspend fun recoverStatisticsMedia(post: Post, failed: com.theoriacodex.domain.model.ImageRef): Post? =
        viewerRouteWorkflow.recoverMedia(post, failed, ViewerStreamSource.RECENTS)
}

@Composable
internal fun rememberTheoriaShell(
    container: TheoriaAppContainer,
    viewerSessions: ViewerSessionRetentionViewModel,
    appShellOwner: AppShellViewModel,
): TheoriaShell {
    val navController = rememberNavController()
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val registry = rememberFeedFabRestoreRegistry(container.data.uiRestoreRepository)
    val snackbarHostState = remember { SnackbarHostState() }
    val transfers = rememberLibraryTransferTools(container) { snackbarHostState.showSnackbar(it) }
    val owners = rememberShellOwners(container, appContext)
    val codexImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) ShellDeliveries(appShellOwner, owners.codexImports).openPicked(uri.toString())
    }
    val savedSearches = owners.savedSearches.savedSearches.collectAsStateWithLifecycle()
    val likeTargets = owners.postMutations.likeTargets.collectAsStateWithLifecycle()
    val homeTabRoute = rememberSaveable { mutableStateOf(restoredHomeTab(container.data.homeTabs.lastTab).route) }
    val pendingCreatorProfile = rememberSaveable(stateSaver = CreatorProfileStateSaver) { mutableStateOf<CreatorProfile?>(null) }
    val pagerState = rememberPagerState(initialPage = restoredHomeTab(homeTabRoute.value).ordinal) { TopLevelDestination.entries.size }
    val routes = viewModel<RouteOwners>()
    val pendingSave = remember { PendingCodexSave(routes.searchSaves) }
    val overlays = remember { ShellOverlays() }
    val navigation = remember(navController, pagerState) { HomeNavigation(navController, homeTabRoute, pagerState, scope) }
    return remember(container, viewerSessions, appShellOwner, appContext, scope, registry, transfers, owners, codexImportLauncher, navigation) {
        TheoriaShell(
            container, viewerSessions, appShellOwner, appContext, scope, snackbarHostState, registry, transfers, owners,
            codexImportLauncher, routes, navigation, pendingSave, overlays, savedSearches, likeTargets, pendingCreatorProfile,
        )
    }
}
