package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import com.theoriacodex.app.codex.CodexDetailScreen
import com.theoriacodex.app.codex.LibraryRead
import com.theoriacodex.app.codex.codexLoad
import com.theoriacodex.app.codex.retryingLibraryRead
import com.theoriacodex.app.codex.CodexHeaderActions
import com.theoriacodex.app.codex.CodexSmartMode
import com.theoriacodex.app.codex.CodexUndoAnchors
import com.theoriacodex.app.codex.SmartCodexEntries
import com.theoriacodex.app.codex.SmartCodexMembersState
import com.theoriacodex.app.codex.readableSmartRule
import com.theoriacodex.app.codex.rememberLibraryPosts
import com.theoriacodex.app.codex.rememberSmartCodexMembers
import com.theoriacodex.app.codex.rememberSortedCodexPosts
import com.theoriacodex.app.codex.smartFilterEdits
import com.theoriacodex.app.codex.smartViewState
import com.theoriacodex.app.codex.withSmartRule
import com.theoriacodex.app.media.MediaDurationRouteViewModel
import com.theoriacodex.app.ui.components.codexFeedFabContext
import com.theoriacodex.app.ui.components.feedDurations
import com.theoriacodex.app.ui.routes.rememberCodexContentFlows
import com.theoriacodex.app.ui.routes.rememberRetained
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.data.repository.CodexSortMode
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
internal fun SmartCodexDestination(shell: TheoriaShell, entry: NavBackStackEntry, codexId: String) {
    val profileId = ProfileLibraryIds.ownerOf(codexId)
    val settings = shell.data.settingsRepository
    val gate = viewModel(key = "library-access-$profileId") { LibraryAccessViewModel(profileId, settings.observeSettings()) }
    val access = gate.access.collectAsStateWithLifecycle().value ?: return
    if (access.open) SmartCodexContent(shell, entry, codexId, profileId, access.resolveDurations) else LeaveWhenOnTop(shell, entry)
}

@Composable
private fun SmartCodexContent(shell: TheoriaShell, entry: NavBackStackEntry, codexId: String, profileId: String, resolveDurations: Boolean) {
    val fabContext = codexFeedFabContext(codexId)
    val view = shell.feedFabRestoreRegistry.state(fabContext) ?: return
    val sortMode = librarySort(view)
    val smart = rememberSmartRule(shell, codexId)
    val lookup = smart.lookup
    val rule = smart.rule
    val (library, members, read) = rememberSmartLibraryMembers(shell, profileId, rule, sortMode)
    val durationOwner = viewModel<MediaDurationRouteViewModel>(
        key = "smart-codex-duration-$codexId",
        factory = MediaDurationRouteViewModel.factory(shell.features.mediaDurationCoordinator, "codex-detail:$codexId"),
    )
    val durationStates by durationOwner.states.collectAsStateWithLifecycle()
    val posts = rememberSortedCodexPosts(codexId, members.members, sortMode, emptyMap(), durationStates, profileId)
    SideEffect { durationOwner.synchronize(identity = codexId, posts = posts.orEmpty(), resolveInBackground = resolveDurations) }
    val available by shell.sources.availableSources.collectAsStateWithLifecycle()
    val tagSheet = entry.codexTagSheetRequest()
    val onEdit = smart.onEdit
    CodexDetailScreen(
        codexId = codexId,
        codexName = lookup?.codex?.name,
        headerActions = CodexHeaderActions(
            onRename = { name -> shell.owners.codexCommands.rename(codexId, name, CodexUndoAnchors.detail(codexId)) },
            onOpenActions = { displayed -> shell.overlays.openCodexActions(codexId, displayed) },
            onTopUpOffline = null,
        ),
        emptyMessage = members.message,
        load = read.takeUnless { lookup != null && rule == null }.codexLoad(pending = lookup == null || posts == null),
        posts = posts.orEmpty(),
        sortMode = sortMode,
        availableSources = available,
        pixivUgoiraClient = shell.sources.pixivUgoiraClient,
        durations = durationOwner.feedDurations(durationStates, resolveDurations),
        resolvePostById = { postId -> shell.viewerRouteWorkflow.resolvePost(postId, ViewerStreamSource.CODEX) },
        onOpenViewer = { shown, index, filters -> shell.openCodexViewer(codexId, shown, index, filters) },
        onRemovePosts = {},
        onAddPostsToAnotherCodex = { shown -> shell.pendingSave.request(shown) },
        onSavePostToDevice = { post ->
            shell.transfers.downloads.submitPosts(listOf(post), originLabel = "Codex · ${lookup?.codex?.name ?: "Collection"}")
            shell.transfers.showDownloads = true
        },
        onGoToSearch = { shell.showSearch() },
        onBack = { shell.navController.popBackStack() },
        fabRestoreState = view.withSmartRule(rule),
        onFabRestoreStateChange = { updated ->
            rule?.let { current -> updated.smartFilterEdits(current).forEach(onEdit) }
            shell.feedFabRestoreRegistry.update(fabContext, updated.smartViewState())
        },
        onSearchSites = shell::searchFromCodex,
        tagSheetRequested = tagSheet.requested,
        onTagSheetRequestHandled = tagSheet.onHandled,
        predictedTags = shell.features.pictureTags.library,
        usageSorts = false,
        smart = CodexSmartMode(rule, library.orEmpty(), onEdit),
        smartEntries = rememberSmartCodexEntries(shell, profileId, offerSave = false, view),
    )
}

@Composable
internal fun rememberSmartCodexEntries(shell: TheoriaShell, profileId: String, offerSave: Boolean, view: FeedFabRestoreState): SmartCodexEntries {
    val ready by shell.features.pictureLikeness.ready.collectAsStateWithLifecycle()
    val latestView by rememberUpdatedState(view)
    return remember(shell, profileId, offerSave, ready) {
        SmartCodexEntries(offerSave, ready) { rule, name ->
            val origin = shell.navController.currentBackStackEntry
            shell.scope.launch {
                val created = runCatchingPreservingCancellation { shell.data.codexRepository.createSmartCodex(profileId, name, rule) }.getOrNull()
                    ?: return@launch shell.toast("Could not create Smart Codex")
                shell.feedFabRestoreRegistry.update(codexFeedFabContext(created.codexId), latestView.smartViewState())
                if (shell.navController.currentBackStackEntry == origin) shell.navController.navigate(AppRoute.codexDetail(created.codexId))
            }
        }
    }
}

private class SmartLookup(val codex: Codex?)

private class SmartRuleState(val lookup: SmartLookup?, val rule: SmartCodexRule?, val onEdit: (SmartRuleEdit) -> Unit)

@Composable
private fun rememberSmartRule(shell: TheoriaShell, codexId: String): SmartRuleState {
    val repository = shell.data.codexRepository
    val lookup by remember(codexId) { repository.observeCodex(codexId).map(::SmartLookup) }.collectAsStateWithLifecycle(null)
    val writes = remember(codexId) { Mutex() }
    return SmartRuleState(lookup, lookup?.codex?.readableSmartRule) { edit ->
        shell.scope.launch {
            val written = writes.withLock {
                runCatchingPreservingCancellation { repository.editSmartRule(codexId, edit) }.getOrDefault(false)
            }
            if (!written) shell.toast("Could not update Smart Codex")
        }
    }
}

@Composable
private fun rememberSmartLibraryMembers(
    shell: TheoriaShell,
    profileId: String,
    rule: SmartCodexRule?,
    sortMode: CodexSortMode,
): SmartLibraryState {
    val repository = shell.data.codexRepository
    val codices = rememberRetained("codices") { repository.observeCodices().retryingLibraryRead() }.value
    val read by rememberRetained(libraryViewerId(profileId), rememberCodexContentFlows()) { libraryFlow(repository, profileId) }
    val library = rememberLibraryPosts(profileId, (read as? LibraryRead.Ready)?.value, sortMode).takeIf { codices != null }
    val scope = remember(codices, profileId) { ProfileLibraryIds.libraryScope(profileId, codices.orEmpty().map(Codex::codexId)) }
    val members = rememberSmartCodexMembers(library, rule, shell.features.pictureTags.library, shell.features.pictureLikeness, scope)
    return SmartLibraryState(library, members, read)
}

private data class SmartLibraryState(val library: List<Post>?, val members: SmartCodexMembersState, val read: LibraryRead<List<LibraryPost>>?)
