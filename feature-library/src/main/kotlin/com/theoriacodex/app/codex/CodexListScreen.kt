package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.ProfileLibraryIds
import kotlinx.coroutines.flow.flowOf
import com.theoriacodex.app.library.LibrarySectionHeader
import com.theoriacodex.app.media.LibraryTransfersButton
import com.theoriacodex.app.media.LibraryTransfersPresence
import com.theoriacodex.app.ui.undo.SurfaceLeaveEffect
import com.theoriacodex.app.ui.undo.UndoLeaveEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Recommend
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.components.ActionMenuDetailText
import com.theoriacodex.app.ui.components.ActionMenuDivider
import com.theoriacodex.app.ui.components.ActionMenuFollowUpRow
import com.theoriacodex.app.ui.components.ActionMenuHeader
import com.theoriacodex.app.ui.components.ActionMenuRow
import com.theoriacodex.app.ui.components.ActionMenuSheet
import com.theoriacodex.app.ui.components.ConfirmDialog
import com.theoriacodex.app.ui.components.NameEntryDialog
import com.theoriacodex.domain.model.Codex
import androidx.compose.material.icons.filled.AutoAwesome

@Composable
internal fun CodexListContent(
    presentation: CodexListPresentation,
    state: CodexListUiState,
    actions: CodexListActions,
    header: LibrarySectionHeader,
    transfers: CodexListTransfers?,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        header { CodexListHeaderActions(presentation, state, actions, transfers) }
        UndoLeaveEffect(CodexUndoAnchors.LIBRARY_SCOPE)
        SurfaceLeaveEffect(onLeave = actions.leaveLibrary)

        CodexGrid(presentation, state, actions)
    }
}

@Composable
private fun CodexListHeaderActions(
    presentation: CodexListPresentation,
    state: CodexListUiState,
    actions: CodexListActions,
    transfers: CodexListTransfers?,
) {
    CodexSearchChip("Search Library", onClick = { actions.searchLibrary?.invoke() }, enabled = actions.searchLibrary != null)
    val status = transfers?.status?.value
    if (status?.presence == LibraryTransfersPresence.ACTIVE) {
        Box(Modifier.padding(start = 8.dp)) { LibraryTransfersButton(status, transfers.open) }
    }
    CodexLibraryActionsMenu(
        sort = presentation.librarySort,
        onSortChange = actions.setLibrarySort,
        onNewCodex = { state.showCreateDialog = true },
        onOpenTransfers = transfers?.open?.takeIf { status?.presence == LibraryTransfersPresence.IDLE },
    )
}

@Composable
internal fun CodexListOverlays(
    presentation: CodexListPresentation,
    state: CodexListUiState,
    actions: CodexListActions,
) {
    val codices = presentation.codices
    CodexCleaningOverlay(presentation, state, actions)
    CodexNameOverlays(state, actions)
    CodexDeleteConfirmation(state, presentation.likesCodexId, actions.deleteCodex)

    val actionCodex = state.actionTarget?.let { target ->
        codices.firstOrNull { codex -> codex.codexId == target.codexId } ?: target
    }
    if (actionCodex != null) {
        CodexActionSheet(actionCodex, presentation, state, actions)
    }

    CodexAutoSaveOverlay(presentation, state, actions)
}

@Composable
private fun CodexCleaningOverlay(presentation: CodexListPresentation, state: CodexListUiState, actions: CodexListActions) {
    val codices = presentation.codices
    val target = codices.firstOrNull { it.codexId == state.cleaningTargetId } ?: return
    val comparisonIds = remember(target, codices) { codexCleaningComparisons(target, codices).map(Codex::codexId) }
    val matches by remember(target.codexId, comparisonIds, presentation.observeCleaningMatches) {
        presentation.observeCleaningMatches(target.codexId, comparisonIds)
    }.collectAsStateWithLifecycle(emptyMap())
    val isLikesCodex = target.codexId == presentation.likesCodexId
    val copies by remember(target.codexId, comparisonIds, presentation.observeCleaningCopies, isLikesCodex) {
        if (isLikesCodex) flowOf(emptyMap()) else presentation.observeCleaningCopies(target.codexId, comparisonIds)
    }.collectAsStateWithLifecycle(emptyMap())
    CodexCleaningSheet(
        target = target,
        codices = codices,
        isLikesCodex = isLikesCodex,
        matches = matches,
        copies = copies,
        onDismiss = { state.cleaningTargetId = null },
        onClean = { comparisonIds ->
            state.cleaningTargetId = null
            actions.cleanCodex(target.codexId, comparisonIds)
        },
        onReview = rememberCleaningReview(target.codexId.takeUnless { isLikesCodex }) { state.cleaningTargetId = null },
    )
}

@Composable
private fun CodexAutoSaveOverlay(
    presentation: CodexListPresentation,
    state: CodexListUiState,
    actions: CodexListActions,
) {
    val target = state.autoSaveTarget ?: return
    val codex = presentation.codices.firstOrNull { it.codexId == target.codexId } ?: target
    CodexAutoSaveSheet(
        codexName = codex.name,
        automaticTags = codex.automaticTags,
        tagOptionsBySource = presentation.searchTagOptions[codex.codexId].orEmpty(),
        loading = presentation.actionLoading,
        failed = presentation.actionFailed,
        onRetry = presentation.retryActionOptions,
        onSetAutomaticTag = { tag, enabled -> actions.setAutomaticTag(codex.codexId, tag, enabled) },
        onDismiss = { state.autoSaveTarget = null },
    )
}

@Composable
private fun CodexNameOverlays(state: CodexListUiState, actions: CodexListActions) {
    if (state.showCreateDialog) {
        NameEntryDialog(
            title = "Create Codex",
            initialName = "",
            onDismiss = { state.showCreateDialog = false },
            onSave = { name ->
                actions.createCodex(name)
                state.showCreateDialog = false
            },
            extraAction = {
                TextButton(onClick = {
                    state.showCreateDialog = false
                    actions.importCodex()
                }) { Text("Import") }
            },
        )
    }
    state.renameTarget?.let { codex ->
        NameEntryDialog(
            title = "Rename Codex",
            initialName = codex.name,
            onDismiss = { state.renameTarget = null },
            onSave = { name ->
                actions.renameCodex(codex.codexId, name)
                state.renameTarget = null
            },
        )
    }
}

@Composable
private fun CodexDeleteConfirmation(
    state: CodexListUiState,
    likesCodexId: String,
    onDeleteCodex: (String) -> Unit,
) {
    val codex = state.deleteTarget ?: return
    if (codex.codexId != likesCodexId) return
    ConfirmDialog(
        title = "Clear likes?",
        text = "Every post liked in this profile is unliked.",
        confirmLabel = "Clear",
        onConfirm = {
            onDeleteCodex(codex.codexId)
            state.deleteTarget = null
        },
        onDismiss = { state.deleteTarget = null },
    )
}

@Composable
private fun CodexActionSheet(
    codex: Codex,
    presentation: CodexListPresentation,
    state: CodexListUiState,
    actions: CodexListActions,
) {
    val isLikesCodex = codex.codexId == presentation.likesCodexId
    val holdsItems = ProfileLibraryIds.holdsItems(codex.codexId)
    val hasPosts = (presentation.itemCounts[codex.codexId] ?: 0) > 0
    ActionMenuSheet(onDismiss = { state.actionTarget = null }) {
        CodexActionHeader(codex, presentation)
        if (!isLikesCodex && holdsItems) {
            ActionMenuFollowUpRow(Icons.Default.AutoAwesome, "Auto-save") {
                state.autoSaveTarget = codex
                state.actionTarget = null
            }
        }
        CodexActionRows(
            codex = codex,
            isLikesCodex = isLikesCodex,
            holdsItems = holdsItems,
            hasPosts = hasPosts,
            hasShownPosts = presentation.actionPosts?.isNotEmpty() ?: hasPosts,
            renameInPlace = presentation.renameInPlace,
            state = state,
            actions = actions,
        )
    }
}

@Composable
private fun CodexActionHeader(codex: Codex, presentation: CodexListPresentation) {
    val itemCount = presentation.itemCounts[codex.codexId]
    ActionMenuHeader(
        title = codex.name,
        image = { modifier ->
            CodexCoverImage(presentation.coverCandidates[codex.codexId].orEmpty(), codex.name, modifier) {
                Icon(Icons.Default.Image, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        details = { itemCount?.let { ActionMenuDetailText(codexPostCount(it)) } },
    )
}

@Composable
private fun CodexActionRows(
    codex: Codex,
    isLikesCodex: Boolean,
    holdsItems: Boolean,
    hasPosts: Boolean,
    hasShownPosts: Boolean,
    renameInPlace: Boolean,
    state: CodexListUiState,
    actions: CodexListActions,
) {
    val close = { state.actionTarget = null }
    actions.playCodex?.let { play -> ActionMenuRow(Icons.Default.PlayArrow, "Play", hasShownPosts) { close(); play(codex.codexId) } }
    ActionMenuRow(Icons.Default.Sell, "Filter by tag", hasPosts) { close(); actions.filterByTag(codex.codexId) }
    actions.moreLikeCodex?.let { moreLike ->
        ActionMenuRow(Icons.Default.Recommend, "More like this Codex", hasShownPosts) { close(); moreLike(codex) }
    }
    if (holdsItems) {
        ActionMenuRow(Icons.Default.Share, "Share") { close(); actions.shareCodex(codex.codexId) }
        ActionMenuDivider()
        ActionMenuRow(Icons.Default.Download, "Save to device") { close(); actions.downloadCodex(codex.codexId) }
        actions.makeAvailableOffline?.let { makeOffline -> CodexOfflineMenuRow(codex.codexId, close, makeOffline) }
    }
    ActionMenuDivider()
    if (!renameInPlace && !isLikesCodex) ActionMenuRow(Icons.Default.Edit, "Rename") { state.renameTarget = codex; close() }
    if (holdsItems) ActionMenuRow(Icons.Default.CleaningServices, "Clean") { close(); state.cleaningTargetId = codex.codexId }
    ActionMenuRow(
        icon = Icons.Default.Delete,
        label = if (isLikesCodex) "Clear likes" else "Delete Codex",
        tint = MaterialTheme.colorScheme.error,
    ) {
        close()
        if (isLikesCodex) state.deleteTarget = codex else actions.deleteCodex(codex.codexId)
    }
}
