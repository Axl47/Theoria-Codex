package com.theoriacodex.app.codex

import com.theoriacodex.app.library.BareSectionHeader
import com.theoriacodex.app.library.LibrarySectionHeader
import com.theoriacodex.app.media.LibraryTransfersStatus
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.data.repository.CodexLibrarySort
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.Flow
import com.theoriacodex.app.ui.undo.PendingRemoval
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@Composable
fun CodexListScreen(
    codices: List<Codex>,
    itemCounts: Map<String, Int>,
    codexCoverCandidates: Map<String, List<CodexCoverCandidate>>,
    observeActionOptions: (String) -> Flow<CodexActionOptions>,
    onOpenCodex: (String) -> Unit,
    onImportCodex: () -> Unit,
    onDownloadCodex: (String) -> Unit,
    onShareCodex: (String) -> Unit,
    onFilterByTag: (String) -> Unit,
    onCommitReorder: (List<String>) -> Unit,
    onCreateCodex: (String) -> Unit,
    onRenameCodex: (String, String) -> Unit,
    onSetAutomaticTag: (String, CodexAutomaticTag, Boolean) -> Unit,
    onDeleteCodex: (String) -> Unit,
    likesCodexId: String,
    onCleanCodex: (String, Set<String>) -> Unit,
    onMakeAvailableOffline: ((String) -> Unit)? = null,
    initialActionCodexId: String? = null,
    onActionsDismissed: () -> Unit = {},
    librarySort: CodexLibrarySort = CodexLibrarySort.MANUAL,
    onLibrarySortChange: (CodexLibrarySort) -> Unit = {},
    libraryUsage: Map<String, CodexUsage>? = null,
    observeCleaningMatches: (String, List<String>) -> Flow<Map<String, Set<PostId>>> = { _, _ -> flowOf(emptyMap()) },
    observeCleaningCopies: (String, List<String>) -> Flow<Map<String, Set<PostId>>> = { _, _ -> flowOf(emptyMap()) },
    header: LibrarySectionHeader = BareSectionHeader,
    deletes: CodexListDeletes = CodexListDeletes(),
    reorderFailures: Flow<List<String>> = emptyFlow(),
    renameInPlace: Boolean = false,
    onSearchLibrary: (() -> Unit)? = null,
    actionPosts: List<Post>? = null,
    onMoreLikeCodex: ((Codex) -> Unit)? = null,
    onPlayCodex: ((String) -> Unit)? = null,
    transfers: CodexListTransfers? = null,
) {
    val state = remember {
        CodexListUiState().apply {
            actionTarget = codices.firstOrNull { it.codexId == initialActionCodexId }
        }
    }
    val targetId = state.actionTarget?.codexId ?: state.autoSaveTarget?.codexId
    var retry by remember(targetId) { mutableIntStateOf(0) }
    val options = key(targetId, retry) { rememberCodexActionOptions(targetId, observeActionOptions) }
    val presentation = CodexListPresentation(
        codices, itemCounts, codexCoverCandidates,
        targetId?.let { mapOf(it to options.options.tags) }.orEmpty(), likesCodexId,
        actionLoading = options.loading,
        actionFailed = options.failed,
        retryActionOptions = { retry++ },
        librarySort = librarySort,
        libraryUsage = libraryUsage,
        observeCleaningMatches = observeCleaningMatches,
        observeCleaningCopies = observeCleaningCopies,
        pendingDeletes = deletes.pending,
        reorderFailures = reorderFailures,
        renameInPlace = renameInPlace,
        actionPosts = actionPosts,
    )
    val actions = CodexListActions(
        onOpenCodex, onImportCodex, onDownloadCodex, onShareCodex, onFilterByTag,
        onCommitReorder, onCreateCodex, onRenameCodex, onSetAutomaticTag, onDeleteCodex,
        onCleanCodex, onMakeAvailableOffline, onLibrarySortChange, deletes.act, deletes.commit,
        searchLibrary = onSearchLibrary,
        moreLikeCodex = onMoreLikeCodex,
        playCodex = onPlayCodex,
    )
    LaunchedEffect(codices) { state.synchronizeCodices(codices) }
    if (initialActionCodexId == null) CodexListContent(presentation, state, actions, header, transfers)
    val hasOverlay = state.actionTarget != null || state.autoSaveTarget != null ||
        state.renameTarget != null ||
        state.deleteTarget != null || state.cleaningTargetId != null
    LaunchedEffect(hasOverlay) {
        if (initialActionCodexId != null && !hasOverlay) onActionsDismissed()
    }
    CodexListOverlays(presentation, state, actions)
}

class CodexListTransfers(val status: State<LibraryTransfersStatus>, val open: () -> Unit)

class CodexListDeletes(
    val pending: Map<String, PendingRemoval> = emptyMap(),
    val act: (String) -> Unit = {},
    val commit: () -> Unit = {},
)

private data class CodexActionLoad(
    val options: CodexActionOptions = CodexActionOptions(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)

@Composable
private fun rememberCodexActionOptions(
    codexId: String?,
    observe: (String) -> Flow<CodexActionOptions>,
): CodexActionLoad {
    if (codexId == null) return CodexActionLoad()
    val flow = remember(codexId, observe) {
        observe(codexId).map { CodexActionLoad(options = it) }
            .catch { emit(CodexActionLoad(failed = true)) }
    }
    return flow.collectAsStateWithLifecycle(initialValue = CodexActionLoad(loading = true)).value
}
