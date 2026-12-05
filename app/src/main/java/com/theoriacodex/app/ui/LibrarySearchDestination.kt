package com.theoriacodex.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import com.theoriacodex.app.codex.CodexDetailScreen
import com.theoriacodex.app.codex.LibrarySearchHeader
import com.theoriacodex.app.codex.libraryPosts
import com.theoriacodex.app.codex.refineLibraryPosts
import com.theoriacodex.app.codex.storeOrder
import com.theoriacodex.app.codex.usesDuration
import com.theoriacodex.app.codex.usesUsage
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.app.media.MediaDurationRouteViewModel
import com.theoriacodex.app.media.knownMediaDurations
import com.theoriacodex.app.ui.components.feedDurations
import com.theoriacodex.app.ui.routes.activeRecommendationProfile
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun LibrarySearchDestination(shell: TheoriaShell, entry: NavBackStackEntry) {
    BackHandler { shell.navController.popBackStack() }
    val profileId = requireNotNull(entry.arguments?.getString("profileId"))
    val libraryId = libraryViewerId(profileId)
    val durationOwner = viewModel<MediaDurationRouteViewModel>(
        key = "library-duration-$profileId",
        factory = MediaDurationRouteViewModel.factory(shell.features.mediaDurationCoordinator, libraryId),
    )
    val library = rememberLibrarySearchViewModel(shell, profileId, durationOwner)
    val access = library.access.collectAsStateWithLifecycle().value ?: return
    if (!access.open) {
        LaunchedEffect(entry) { shell.navController.popBackStack(entry.destination.id, inclusive = true) }
        return
    }
    val fabRestoreState = shell.feedFabRestoreRegistry.state(libraryId) ?: return
    val sortMode = library.sortMode.collectAsStateWithLifecycle().value ?: return
    val posts by library.posts.collectAsStateWithLifecycle()
    val durationStates by durationOwner.states.collectAsStateWithLifecycle()
    val resolveDurations = access.resolveDurations
    val available by shell.sources.availableSources.collectAsStateWithLifecycle()
    val tagSheet = entry.codexTagSheetRequest()
    CodexDetailScreen(
        codexId = libraryId,
        codexName = "Library",
        customHeader = { feed, _ -> LibrarySearchHeader(feed, posts.orEmpty().size) { shell.navController.popBackStack() } },
        loading = posts == null,
        posts = posts.orEmpty(),
        sortMode = sortMode,
        availableSources = available,
        pixivUgoiraClient = shell.sources.pixivUgoiraClient,
        durations = durationOwner.feedDurations(durationStates, resolveDurations),
        resolvePostById = { postId -> shell.viewerRouteWorkflow.resolvePost(postId, ViewerStreamSource.CODEX) },
        onOpenViewer = { shown, index -> shell.openLibraryViewer(profileId, shown, index) },
        onRemovePosts = {},
        onAddPostsToAnotherCodex = { shown -> shell.pendingSave.request(shown) },
        onSavePostToDevice = { post ->
            shell.transfers.downloads.submitPosts(listOf(post), originLabel = "Library")
            shell.transfers.showDownloads = true
        },
        onGoToSearch = { shell.navigation.goToTab(TopLevelDestination.Search) },
        onBack = { shell.navController.popBackStack() },
        fabRestoreState = fabRestoreState,
        onFabRestoreStateChange = { updated -> shell.feedFabRestoreRegistry.update(libraryId, updated) },
        onSearchSites = shell::searchFromCodex,
        tagSheetRequested = tagSheet.requested,
        onTagSheetRequestHandled = tagSheet.onHandled,
        predictedTags = shell.features.pictureTags.library,
        usageSorts = false,
    )
}

internal const val LIBRARY_VIEWER_PREFIX = "library:"

internal fun libraryViewerId(profileId: String): String = "$LIBRARY_VIEWER_PREFIX$profileId"

@OptIn(ExperimentalCoroutinesApi::class)
internal fun libraryFlow(repository: CodexRepository, profileId: String): Flow<List<LibraryPost>> =
    repository.observeCodices()
        .map { codices ->
            codices.mapTo(sortedSetOf(ProfileLibraryIds.likes(profileId))) { it.codexId }
                .filterTo(LinkedHashSet()) { ProfileLibraryIds.belongsTo(it, profileId) }
        }
        .distinctUntilChanged()
        .flatMapLatest(repository::observeLibrary)

@Composable
private fun rememberLibrarySearchViewModel(shell: TheoriaShell, profileId: String, durations: MediaDurationRouteViewModel): LibrarySearchViewModel {
    val settings = shell.data.settingsRepository
    val codices = shell.data.codexRepository
    val registry = shell.feedFabRestoreRegistry
    val libraryId = libraryViewerId(profileId)
    return viewModel(key = "library-search-$profileId") {
        LibrarySearchViewModel(
            profileId = profileId,
            settings = settings.observeSettings(),
            sorts = snapshotFlow { registry.state(libraryId) }.filterNotNull().map(::librarySort),
            rows = libraryFlow(codices, profileId),
            knownDurations = durations.states.map { states -> { posts: List<Post> -> knownMediaDurations(posts, states) } },
            synchronizeDurations = { posts, resolve -> durations.synchronize(libraryId, posts, resolve) },
        )
    }
}

internal fun librarySort(restore: FeedFabRestoreState): CodexSortMode =
    restore.sortMode?.let { encoded -> CodexSortMode.entries.firstOrNull { it.name == encoded } }?.takeUnless { it.usesUsage }
        ?: CodexSortMode.NEWEST_SAVED

internal data class LibraryAccess(val open: Boolean, val resolveDurations: Boolean)

private class LibraryOrder(val stored: List<Post>, val sort: CodexSortMode, val known: Map<PostId, Long>) {
    fun sameAs(other: LibraryOrder) = stored === other.stored && sort == other.sort && known == other.known
}

internal class LibrarySearchViewModel(
    profileId: String,
    settings: Flow<AppSettings>,
    sorts: Flow<CodexSortMode>,
    rows: Flow<List<LibraryPost>>,
    knownDurations: Flow<(List<Post>) -> Map<PostId, Long>>,
    synchronizeDurations: (List<Post>, Boolean) -> Unit,
    background: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    val access: StateFlow<LibraryAccess?> = settings
        .map { stored -> LibraryAccess(stored.activeRecommendationProfile().profileId == profileId, stored.contentFilters.resolveUnknownAnimatedDurations) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val sortMode: StateFlow<CodexSortMode?> = sorts.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val stored = combine(rows, sortMode.filterNotNull().map { it.storeOrder }.distinctUntilChanged(), ::libraryPosts).flowOn(background)

    val posts: StateFlow<List<Post>?> = combine(stored, sortMode.filterNotNull(), knownDurations) { list, sort, known ->
        LibraryOrder(list, sort, if (sort.usesDuration) known(list) else emptyMap())
    }
        .distinctUntilChanged(LibraryOrder::sameAs)
        .map { order -> refineLibraryPosts(order.stored, order.sort, order.known) }
        .flowOn(background)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            combine(posts.filterNotNull(), access.filterNotNull().map { it.resolveDurations }.distinctUntilChanged(), ::Pair)
                .collect { (shown, resolve) -> synchronizeDurations(shown, resolve) }
        }
    }
}
