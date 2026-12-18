package com.theoriacodex.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import com.theoriacodex.app.codex.CodexDetailScreen
import com.theoriacodex.app.codex.LIBRARY_READ_FAILED
import com.theoriacodex.app.codex.LibraryRead
import com.theoriacodex.app.codex.libraryReads
import com.theoriacodex.app.codex.LibrarySearchHeader
import com.theoriacodex.app.codex.PhraseSearch
import com.theoriacodex.app.codex.rememberRankedPosts
import com.theoriacodex.app.vision.libraryScope
import androidx.compose.runtime.remember
import androidx.lifecycle.createSavedStateHandle
import com.theoriacodex.app.codex.usesUsage
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.app.media.MediaDurationRouteViewModel
import com.theoriacodex.app.ui.components.feedDurations
import com.theoriacodex.app.ui.routes.activeRecommendationProfile
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.ViewerStreamSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.SideEffect
import androidx.navigation.compose.currentBackStackEntryAsState
import com.theoriacodex.app.codex.rememberLibraryPosts
import com.theoriacodex.app.codex.rememberSortedCodexPosts
import com.theoriacodex.app.ui.routes.rememberCodexContentFlows
import com.theoriacodex.app.ui.routes.rememberRetained

@Composable
internal fun LibrarySearchDestination(shell: TheoriaShell, entry: NavBackStackEntry) {
    BackHandler { shell.navController.popBackStack() }
    val profileId = requireNotNull(entry.arguments?.getString("profileId"))
    val settings = shell.data.settingsRepository
    val gate = viewModel(key = "library-access-$profileId") { LibraryAccessViewModel(profileId, settings.observeSettings()) }
    val access = gate.access.collectAsStateWithLifecycle().value ?: return
    if (access.open) LibrarySearchContent(shell, entry, profileId, access.resolveDurations) else LeaveWhenOnTop(shell, entry)
}

@Composable
internal fun LeaveWhenOnTop(shell: TheoriaShell, entry: NavBackStackEntry) {
    val top by shell.navController.currentBackStackEntryAsState()
    LaunchedEffect(top?.id) { if (shell.navController.currentBackStackEntry?.id == entry.id) shell.navController.popBackStack() }
}

@Composable
private fun LibrarySearchContent(shell: TheoriaShell, entry: NavBackStackEntry, profileId: String, resolveDurations: Boolean) {
    val libraryId = libraryViewerId(profileId)
    val fabRestoreState = shell.feedFabRestoreRegistry.state(libraryId) ?: return
    val sortMode = librarySort(fabRestoreState)
    val read by rememberRetained(libraryId, rememberCodexContentFlows()) { libraryFlow(shell.data.codexRepository, profileId) }
    val failed = read == LibraryRead.Failed
    val stored = rememberLibraryPosts(profileId, (read as? LibraryRead.Ready)?.value, sortMode)
    val durationOwner = viewModel<MediaDurationRouteViewModel>(
        key = "library-duration-$profileId",
        factory = MediaDurationRouteViewModel.factory(shell.features.mediaDurationCoordinator, libraryId),
    )
    val durationStates by durationOwner.states.collectAsStateWithLifecycle()
    val posts = rememberSortedCodexPosts(libraryId, stored, sortMode, emptyMap(), durationStates, profileId)
    SideEffect { durationOwner.synchronize(identity = libraryId, posts = posts.orEmpty(), resolveInBackground = resolveDurations) }
    val available by shell.sources.availableSources.collectAsStateWithLifecycle()
    val tagSheet = entry.codexTagSheetRequest()
    val phraseSearch = rememberPhraseSearch(shell, profileId)
    val feedPosts = rememberRankedPosts(posts, phraseSearch, "codex-detail:$libraryId:phrase")
    CodexDetailScreen(
        codexId = libraryId,
        codexName = "Library",
        customHeader = { feed, _ -> LibrarySearchHeader(feed, posts.orEmpty().size, feedPosts != null, phraseSearch.notSearched) { shell.navController.popBackStack() } },
        emptyMessage = LIBRARY_READ_FAILED.takeIf { failed },
        loading = posts == null && !failed,
        posts = posts.orEmpty(),
        sortMode = sortMode,
        availableSources = available,
        pixivUgoiraClient = shell.sources.pixivUgoiraClient,
        durations = durationOwner.feedDurations(durationStates, resolveDurations),
        resolvePostById = { postId -> shell.viewerRouteWorkflow.resolvePost(postId, ViewerStreamSource.CODEX) },
        onOpenViewer = { shown, index, filters -> shell.openLibraryViewer(profileId, shown, index, filters) },
        onRemovePosts = {},
        onAddPostsToAnotherCodex = { shown -> shell.pendingSave.request(shown) },
        onSavePostToDevice = { post ->
            shell.transfers.downloads.submitPosts(listOf(post), originLabel = "Library")
            shell.transfers.showDownloads = true
        },
        onGoToSearch = { shell.showSearch() },
        onBack = { shell.navController.popBackStack() },
        fabRestoreState = fabRestoreState,
        onFabRestoreStateChange = { updated -> shell.feedFabRestoreRegistry.update(libraryId, updated) },
        onSearchSites = shell::searchFromCodex,
        tagSheetRequested = tagSheet.requested,
        onTagSheetRequestHandled = tagSheet.onHandled,
        predictedTags = shell.features.pictureTags.library,
        usageSorts = false,
        smartEntries = rememberSmartCodexEntries(shell, profileId, offerSave = true, fabRestoreState),
        phraseSearch = phraseSearch,
        feedPosts = feedPosts,
    )
}

@Composable
private fun rememberPhraseSearch(shell: TheoriaShell, profileId: String): PhraseSearch {
    val search = shell.features.descriptionSearch
    val codices = shell.data.codexRepository
    val owner = viewModel(key = "description-search-$profileId") {
        DescriptionSearchViewModel(createSavedStateHandle(), search) { libraryScope(profileId, codices) }
    }
    val state by owner.phrase.collectAsStateWithLifecycle()
    return remember(owner, state) { PhraseSearch(state.ready, state.phrase, state.result, owner::apply, owner::clear, state.revision) }
}

internal const val LIBRARY_VIEWER_PREFIX = "library:"

internal fun libraryViewerId(profileId: String): String = "$LIBRARY_VIEWER_PREFIX$profileId"

@OptIn(ExperimentalCoroutinesApi::class)
internal fun libraryFlow(repository: CodexRepository, profileId: String): Flow<LibraryRead<List<LibraryPost>>> =
    repository.observeCodices()
        .map { codices -> ProfileLibraryIds.libraryScope(profileId, codices.map { it.codexId }) }
        .distinctUntilChanged()
        .flatMapLatest(repository::observeLibrary)
        .libraryReads()

internal fun librarySort(restore: FeedFabRestoreState): CodexSortMode =
    restore.sortMode?.let { encoded -> CodexSortMode.entries.firstOrNull { it.name == encoded } }?.takeUnless { it.usesUsage }
        ?: CodexSortMode.NEWEST_SAVED

internal data class LibraryAccess(val open: Boolean, val resolveDurations: Boolean)

internal class LibraryAccessViewModel(profileId: String, settings: Flow<AppSettings>) : ViewModel() {
    val access: StateFlow<LibraryAccess?> = settings
        .map { stored -> LibraryAccess(stored.activeRecommendationProfile().profileId == profileId, stored.contentFilters.resolveUnknownAnimatedDurations) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}
