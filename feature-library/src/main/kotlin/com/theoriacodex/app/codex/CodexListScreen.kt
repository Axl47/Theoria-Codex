package com.theoriacodex.app.codex

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.library.BareSectionHeader
import com.theoriacodex.app.library.LibrarySectionHeader
import com.theoriacodex.app.media.LibraryTransfersButton
import com.theoriacodex.app.media.LibraryTransfersPresence
import com.theoriacodex.app.media.LibraryTransfersStatus
import com.theoriacodex.app.ui.components.NameEntryDialog
import com.theoriacodex.app.ui.undo.PendingRemoval
import com.theoriacodex.app.ui.undo.SurfaceLeaveEffect
import com.theoriacodex.app.ui.undo.UndoLeaveEffect
import com.theoriacodex.data.repository.CodexLibrarySort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@Composable
fun CodexListScreen(
    library: CodexActionLibrary,
    codexActions: CodexActions,
    onOpenCodex: (String) -> Unit,
    onImportCodex: () -> Unit,
    onCommitReorder: (List<String>) -> Unit,
    onCreateCodex: (String) -> Unit,
    librarySort: CodexLibrarySort = CodexLibrarySort.MANUAL,
    onLibrarySortChange: (CodexLibrarySort) -> Unit = {},
    libraryUsage: Map<String, CodexUsage>? = null,
    header: LibrarySectionHeader = BareSectionHeader,
    deletes: CodexListDeletes = CodexListDeletes(),
    reorderFailures: Flow<List<String>> = emptyFlow(),
    onSearchLibrary: (() -> Unit)? = null,
    transfers: CodexListTransfers? = null,
) {
    val state = remember { CodexActionsState() }
    var creating by remember { mutableStateOf(false) }
    val presentation = CodexListUiState(library, librarySort, libraryUsage, deletes.pending, reorderFailures)
    val actions = CodexListActions(
        openCodex = onOpenCodex,
        newCodex = { creating = true },
        commitReorder = onCommitReorder,
        setLibrarySort = onLibrarySortChange,
        actOnDelete = deletes.act,
        leaveLibrary = deletes.commit,
        searchLibrary = onSearchLibrary,
    )
    CodexListContent(presentation, state, actions, header, transfers)
    if (creating) CodexCreateDialog(onCreateCodex, onImportCodex) { creating = false }
    CodexActionOverlays(library, state, codexActions)
}

class CodexListTransfers(val status: State<LibraryTransfersStatus>, val open: () -> Unit)

class CodexListDeletes(
    val pending: Map<String, PendingRemoval> = emptyMap(),
    val act: (String) -> Unit = {},
    val commit: () -> Unit = {},
)

@Composable
private fun CodexListContent(
    presentation: CodexListUiState,
    state: CodexActionsState,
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
        header { CodexListHeaderActions(presentation.librarySort, actions, transfers) }
        UndoLeaveEffect(CodexUndoAnchors.LIBRARY_SCOPE)
        SurfaceLeaveEffect(onLeave = actions.leaveLibrary)

        CodexGrid(presentation, state, actions)
    }
}

@Composable
private fun CodexListHeaderActions(
    sort: CodexLibrarySort,
    actions: CodexListActions,
    transfers: CodexListTransfers?,
) {
    CodexSearchChip("Search Library", onClick = { actions.searchLibrary?.invoke() }, enabled = actions.searchLibrary != null)
    val status = transfers?.status?.value
    if (status?.presence == LibraryTransfersPresence.ACTIVE) {
        Box(Modifier.padding(start = 8.dp)) { LibraryTransfersButton(status, transfers.open) }
    }
    CodexLibraryActionsMenu(
        sort = sort,
        onSortChange = actions.setLibrarySort,
        onNewCodex = actions.newCodex,
        onOpenTransfers = transfers?.open?.takeIf { status?.presence == LibraryTransfersPresence.IDLE },
    )
}

@Composable
private fun CodexCreateDialog(onCreate: (String) -> Unit, onImport: () -> Unit, onDismiss: () -> Unit) {
    NameEntryDialog(
        title = "Create Codex",
        initialName = "",
        onDismiss = onDismiss,
        onSave = { name ->
            onCreate(name)
            onDismiss()
        },
        extraAction = {
            TextButton(onClick = {
                onDismiss()
                onImport()
            }) { Text("Import") }
        },
    )
}
