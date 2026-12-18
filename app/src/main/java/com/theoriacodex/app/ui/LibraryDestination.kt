package com.theoriacodex.app.ui

import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.Flow
import com.theoriacodex.app.codex.observeCodexCleaningCopies
import com.theoriacodex.app.ui.components.ProvidePostActions
import com.theoriacodex.app.ui.components.ScrollChromeBox
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.theoriacodex.app.checks.InboxButton
import com.theoriacodex.app.checks.InboxRequests
import com.theoriacodex.app.checks.InboxSheet
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.codex.CodexListDeletes
import com.theoriacodex.app.di.extensionAlertsOrNone
import com.theoriacodex.app.codex.CodexListScreen
import com.theoriacodex.app.codex.CodexListTransfers
import com.theoriacodex.app.codex.likesCodexIdForProfile
import com.theoriacodex.app.library.BareSectionHeader
import com.theoriacodex.app.library.LibraryHeader
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.library.LibrarySectionHeader
import com.theoriacodex.app.media.CodexOfflineRemovalUndo
import com.theoriacodex.app.media.MediaDurationRouteViewModel
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.recents.RecentSearchSaves
import com.theoriacodex.app.recents.RecentsClearTarget
import com.theoriacodex.app.recents.RecentsEntryRemoval
import com.theoriacodex.app.recents.RecentsLoading
import com.theoriacodex.app.recents.RecentsRelatedViewModel
import com.theoriacodex.app.recents.RecentsScreen
import com.theoriacodex.app.recents.RecentsUndoAnchor
import com.theoriacodex.app.codex.CodexUndoAnchors
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.app.ui.undo.UndoAnchor
import com.theoriacodex.app.ui.undo.UndoPill
import com.theoriacodex.app.ui.undo.UndoSlot
import com.theoriacodex.app.ui.components.codexFeedFabContext
import com.theoriacodex.app.ui.components.feedDurations
import com.theoriacodex.app.ui.routes.CodexDestinationStateBoundary
import com.theoriacodex.app.ui.routes.RecentsDestinationState
import com.theoriacodex.app.ui.routes.RecentsDestinationStateBoundary
import com.theoriacodex.app.ui.routes.SavedCodexRoute
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ViewerStreamSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
internal fun LibraryDestination(shell: TheoriaShell) {
    val store = shell.data.librarySections
    val section by store.section.collectAsStateWithLifecycle()
    val alerts by shell.container.series.extensionAlertsOrNone.collectAsStateWithLifecycle()
    val marked = if (rememberSavedNewPosts(shell.data).isEmpty()) emptySet() else setOf(LibrarySection.Saved)
    val header: LibrarySectionHeader = { actions ->
        LibraryHeader(
            section, store::select, onOpenSettings = { shell.openSettings() }, marked = marked, extensionAlerts = alerts,
            transfers = { if (section != LibrarySection.Codices) LibraryTransfersHeaderButton(shell.transfers) },
            actions = actions,
        )
    }
    val sectionStates = rememberSaveableStateHolder()
    Box(Modifier.fillMaxSize()) {
        ScrollChromeBox(Modifier.fillMaxSize()) {
            sectionStates.SaveableStateProvider(section.name) {
                when (section) {
                    LibrarySection.Codices -> CodexLibraryDestination(shell, actionCodexId = null, header = header)
                    LibrarySection.Saved -> SavedLibraryDestination(shell, header)
                    LibrarySection.History -> RecentsDestination(shell, header)
                }
            }
        }
        val undoAnchor = when (section) {
            LibrarySection.Codices -> CodexUndoAnchors.Library
            LibrarySection.Saved -> null
            LibrarySection.History -> RecentsUndoAnchor
        }
        Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
            CodexOfflineRemovalUndo()
            undoAnchor?.let { UndoPill(it) }
        }
    }
}

@Composable
private fun SavedLibraryDestination(shell: TheoriaShell, header: LibrarySectionHeader) {
    var inboxOpen by rememberSaveable { mutableStateOf(false) }
    val requested by InboxRequests.requested.collectAsStateWithLifecycle()
    LaunchedEffect(requested) {
        if (requested) {
            inboxOpen = true
            InboxRequests.requested.value = false
        }
    }
    if (inboxOpen) InboxSheet(shell) { inboxOpen = false }
    SavedCodexRoute(
        data = shell.data,
        sources = shell.sources,
        features = shell.features,
        restoreRegistry = shell.feedFabRestoreRegistry,
        onOpenCodex = { shell.navController.navigate(AppRoute.codexDetail(it)) },
        onOpenViewer = shell::openCodexViewer,
        onOpenCodexActions = shell.overlays::openCollectionActions,
        onMoreLike = shell::moreLikeCodex,
        resolvePost = { shell.viewerRouteWorkflow.resolvePost(it, ViewerStreamSource.CODEX) },
        onGoToSearch = { shell.navigation.goToTab(TopLevelDestination.Search) },
        header = { Box(Modifier.padding(horizontal = 16.dp).padding(top = 12.dp)) { header { InboxButton { inboxOpen = true } } } },
    )
}

private fun TheoriaShell.clearRecents(target: RecentsClearTarget, state: RecentsDestinationState, undo: UndoSlot) {
    undo.scope.launch {
        recentsClearWorkflow.clear(
            target = target,
            watchedPosts = state.watchedPosts,
            codexPosts = state.codexPosts,
            searches = state.searches,
            showActionableFeedback = { message, action -> undo.awaitAction(message, RecentsUndoAnchor, action) },
        )
    }
}

@Composable
private fun rememberRecentsDurationOwner(shell: TheoriaShell, state: RecentsDestinationState): MediaDurationRouteViewModel {
    val durationOwner = viewModel<MediaDurationRouteViewModel>(
        key = "recents-duration-owner",
        factory = MediaDurationRouteViewModel.factory(shell.features.mediaDurationCoordinator, "recents"),
    )
    SideEffect {
        durationOwner.synchronize(
            identity = "recents",
            posts = (state.watchedPosts + state.codexPosts).map(RecentPostEntry::post),
            resolveInBackground = false,
        )
    }
    return durationOwner
}

@Composable
private fun RecentsDestination(shell: TheoriaShell, header: LibrarySectionHeader) {
    val undo = LocalUndoSlot.current
    val removal = viewModel(key = "recents-entry-removal") { RecentsEntryRemoval(shell.data.recentsRepository, undo, undo.scope) }
    val removedSearch by removal.removedSearch.collectAsStateWithLifecycle()
    val inProgress = rememberInProgress(shell)
    val savedSearchOwner = shell.owners.savedSearches
    val savedSearches by savedSearchOwner.savedSearches.collectAsStateWithLifecycle()
    val justSavedSearchId by savedSearchOwner.justSavedId.collectAsStateWithLifecycle()
    RecentsDestinationStateBoundary(shell.data, loading = { RecentsLoading(header) }) { state ->
        ReportLaunchContent(TopLevelDestination.Library)
        val durationOwner = rememberRecentsDurationOwner(shell, state)
        val relatedOwner = viewModel<RecentsRelatedViewModel>(
            key = "recents-related-owner",
            factory = RecentsRelatedViewModel.factory(shell.features.relatedPosts),
        )
        ProvidePostActions(toggleLike = { post ->
            shell.toggleLikeAndSyncCodex(post) { outcome -> relatedOwner.related.onLikeCommitted(post, outcome) }
        }) {
            RecentsScreen(
                related = rememberRelatedShelfBinding(shell, relatedOwner.state, relatedOwner.related),
                onShownPostsChanged = relatedOwner::showing,
                saves = RecentSearchSaves(savedSearches, justSavedSearchId, savedSearchOwner::saveInPlace, savedSearchOwner::rename),
                onRemoveSearch = removal::removeSearch,
                onRemovePost = removal::removePost,
                removedSearch = removedSearch,
                watchedPosts = state.watchedPosts,
                codexPosts = state.codexPosts,
                searches = state.searches,
                activity = state.activity,
                pixivUgoiraClient = shell.sources.pixivUgoiraClient,
                durations = durationOwner.feedDurations(MediaDurationStates.EMPTY, resolveInBackground = false),
                onGoToSearch = { shell.navigation.showTab(TopLevelDestination.Search) },
                onOpenWatchedPost = { entries, index -> shell.openRecentSection(entries, index, RecentPostSection.WATCHED) },
                onOpenCodexPost = { entries, index -> shell.openRecentSection(entries, index, RecentPostSection.CODEX) },
                onStartOver = { post, section ->
                    val entries = if (section == RecentPostSection.CODEX) state.codexPosts else state.watchedPosts
                    val index = entries.indexOfFirst { it.post.id == post.id }
                    if (index >= 0) shell.openRecentSection(entries, index, section, startOver = true)
                },
                onOpenSearch = shell::openHistoricalSearch,
                onClear = { target -> shell.clearRecents(target, state, undo) },
                header = header,
                inProgress = inProgress,
            )
        }
    }
}

@Composable
internal fun CodexLibraryDestination(
    shell: TheoriaShell,
    actionCodexId: String?,
    header: LibrarySectionHeader = BareSectionHeader,
) {
    val commands = shell.owners.codexCommands
    val undoAnchor = if (actionCodexId == null) CodexUndoAnchors.Library else UndoAnchor.App
    val pendingDeletes by commands.pendingDeletes.collectAsStateWithLifecycle()
    val fromDetail = actionCodexId != null &&
        shell.navController.currentBackStackEntry?.arguments?.getString("codexId") == actionCodexId
    CodexDestinationStateBoundary(
        data = shell.data,
        sources = shell.sources,
        savedSortFor = shell::savedCodexSort,
        members = remember(shell, actionCodexId) { shell.codexMembersFor(actionCodexId) },
    ) { state ->
        ReportLaunchContent(TopLevelDestination.Library)
        val shown = shell.overlays.codexActionPosts?.value.takeIf { actionCodexId != null }
        val transfersStatus = rememberLibraryTransfersStatus(shell.transfers)
        CodexListScreen(
            codices = state.visibleCodices,
            itemCounts = state.itemCounts,
            codexCoverCandidates = state.coverCandidates,
            observeActionOptions = state.observeActionOptions,
            onOpenCodex = { codexId -> shell.navController.navigate(AppRoute.codexDetail(codexId)) },
            onImportCodex = { shell.codexImportLauncher.launch(arrayOf("application/json", "text/json", "text/plain")) },
            onDownloadCodex = { codexId -> shell.scope.launch(start = CoroutineStart.UNDISPATCHED) { shell.downloadCodex(codexId) } },
            onMakeAvailableOffline = shell.transfers.offline::makeAvailableOffline,
            onShareCodex = { codexId -> shell.scope.launch(start = CoroutineStart.UNDISPATCHED) { shell.shareCodex(codexId) } },
            onFilterByTag = shell::openCodexTagSheet,
            onCleanCodex = { targetId, comparisonIds ->
                commands.clean(state.activeProfile.profileId, targetId, comparisonIds, undoAnchor)
            },
            onCommitReorder = { ids -> commands.reorder(ids, undoAnchor) },
            onCreateCodex = { name -> commands.create(state.activeProfile.profileId, name, undoAnchor) },
            onRenameCodex = { id, name -> commands.rename(id, name, undoAnchor) },
            onSetAutomaticTag = { id, tag, enabled -> commands.automaticTag(id, tag, enabled, undoAnchor) },
            onDeleteCodex = { id ->
                val name = state.visibleCodices.firstOrNull { it.codexId == id }?.name
                commands.delete(id, state.activeProfile.profileId, undoAnchor, name)
            },
            initialActionCodexId = actionCodexId,
            onActionsDismissed = shell.overlays::closeCodexActions,
            likesCodexId = likesCodexIdForProfile(state.activeProfile.profileId),
            librarySort = state.librarySort,
            libraryUsage = state.libraryUsage,
            observeCleaningMatches = state.observeCleaningMatches,
            observeCleaningCopies = remember(shell) { shell.cleaningCopies() },
            onLibrarySortChange = { sort ->
                shell.scope.launch { shell.data.settingsRepository.updateSettings { it.copy(codexLibrarySort = sort) } }
            },
            header = header,
            deletes = CodexListDeletes(pendingDeletes, commands::actOnDelete, commands::commitDeletes),
            reorderFailures = commands.reorderFailures,
            renameInPlace = fromDetail,
            onSearchLibrary = { shell.openLibrarySearch(state.activeProfile.profileId) }
                .takeIf { state.visibleCodices.any { (state.itemCounts[it.codexId] ?: 0) > 0 } },
            actionPosts = shown,
            onPlayCodex = { codexId -> shell.playCodex(codexId, shown) },
            onMoreLikeCodex = { codex -> shell.moreLikeCodex(codex.codexId, codex.name, shown) },
            transfers = CodexListTransfers(transfersStatus) { shell.transfers.openTransfers(null) },
        )
    }
}

private fun TheoriaShell.cleaningCopies(): (String, List<String>) -> Flow<Map<String, Set<PostId>>> =
    { targetId, comparisonIds -> observeCodexCleaningCopies(data.codexRepository, features.pictureLikeness, targetId, comparisonIds) }

private fun TheoriaShell.savedCodexSort(codexId: String): CodexSortMode =
    feedFabRestoreRegistry.state(codexFeedFabContext(codexId))?.sortMode
        ?.let { saved -> CodexSortMode.entries.firstOrNull { it.name == saved } }
        ?: CodexSortMode.NEWEST_SAVED

private fun TheoriaShell.codexMembersFor(actionCodexId: String?) =
    codexMembers().takeIf { actionCodexId == null || ProfileLibraryIds.isSmartCodex(actionCodexId) }
