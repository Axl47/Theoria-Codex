package com.theoriacodex.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import com.theoriacodex.app.codex.CodexDetailScreen
import com.theoriacodex.app.codex.LibrarySearchHeader
import com.theoriacodex.app.codex.libraryPosts
import com.theoriacodex.app.codex.usesDuration
import com.theoriacodex.app.codex.usesUsage
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.app.media.MediaDurationRouteViewModel
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.ui.components.feedDurations
import com.theoriacodex.app.ui.routes.activeRecommendationProfile
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

@Composable
internal fun LibrarySearchDestination(shell: TheoriaShell, entry: NavBackStackEntry) {
    BackHandler { shell.navController.popBackStack() }
    val profileId = requireNotNull(entry.arguments?.getString("profileId"))
    val stored = remember(shell) { shell.data.settingsRepository.observeSettings() }
    ActiveProfileGate(stored, profileId, onLeave = { shell.navController.popBackStack(entry.destination.id, inclusive = true) }) { settings ->
        LibrarySearchContent(shell, entry, profileId, settings)
    }
}

@Composable
internal fun ActiveProfileGate(settings: Flow<AppSettings>, profileId: String, onLeave: () -> Unit, content: @Composable (AppSettings) -> Unit) {
    val current = settings.collectAsStateWithLifecycle(null).value ?: return
    if (current.activeRecommendationProfile().profileId == profileId) content(current) else LaunchedEffect(Unit) { onLeave() }
}

@Composable
private fun LibrarySearchContent(shell: TheoriaShell, entry: NavBackStackEntry, profileId: String, settings: AppSettings) {
    val libraryId = libraryViewerId(profileId)
    val fabRestoreState = shell.feedFabRestoreRegistry.state(libraryId) ?: return
    val sortMode = fabRestoreState.sortMode?.let { encoded -> CodexSortMode.entries.firstOrNull { it.name == encoded } }
        ?.takeUnless { it.usesUsage } ?: CodexSortMode.NEWEST_SAVED
    val library = viewModel(key = "library-search-$profileId") { LibrarySearchViewModel(shell.data.codexRepository, profileId) }
    val durationOwner = viewModel<MediaDurationRouteViewModel>(
        key = "library-duration-$profileId",
        factory = MediaDurationRouteViewModel.factory(shell.features.mediaDurationCoordinator, libraryId),
    )
    val durationStates by durationOwner.states.collectAsStateWithLifecycle()
    SideEffect { library.order(sortMode, durationStates.takeIf { sortMode.usesDuration }) }
    val posts by library.posts.collectAsStateWithLifecycle()
    val resolveDurations = settings.contentFilters.resolveUnknownAnimatedDurations
    SideEffect { durationOwner.synchronize(identity = libraryId, posts = posts.orEmpty(), resolveInBackground = resolveDurations) }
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

internal class LibrarySearchViewModel(repository: CodexRepository, profileId: String) : ViewModel() {
    private val order = MutableStateFlow<Pair<CodexSortMode, MediaDurationStates?>?>(null)

    val posts: StateFlow<List<Post>?> = combine(libraryFlow(repository, profileId), order.filterNotNull()) { rows, (sort, durations) ->
        libraryPosts(rows, sort, durations)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun order(sort: CodexSortMode, durations: MediaDurationStates?) {
        order.value = sort to durations
    }
}
