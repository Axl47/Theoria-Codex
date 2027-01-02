package com.theoriacodex.app.codex

import com.theoriacodex.app.ui.undo.PendingRemoval
import com.theoriacodex.data.repository.CodexLibrarySort
import com.theoriacodex.domain.model.Codex
import kotlinx.coroutines.flow.Flow

internal class CodexListUiState(
    val library: CodexActionLibrary,
    val librarySort: CodexLibrarySort,
    val libraryUsage: Map<String, CodexUsage>?,
    val pendingDeletes: Map<String, PendingRemoval>,
    val reorderFailures: Flow<List<String>>,
) {
    val libraryCodices: List<Codex> get() = library.codices.filterNot { it.codexId == library.likesCodexId }

    val awaitingSortInputs: Boolean get() {
        val awaitingCounts = librarySort.usesItemCounts && libraryCodices.any { it.codexId !in library.itemCounts }
        return awaitingCounts || librarySort.usesUsage && libraryUsage == null
    }
}

internal class CodexListActions(
    val openCodex: (String) -> Unit,
    val newCodex: () -> Unit,
    val commitReorder: (List<String>) -> Unit,
    val setLibrarySort: (CodexLibrarySort) -> Unit,
    val actOnDelete: (String) -> Unit,
    val leaveLibrary: () -> Unit,
    val searchLibrary: (() -> Unit)?,
)
