package com.theoriacodex.app.codex

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Recommend
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.components.ActionMenuDetailText
import com.theoriacodex.app.ui.components.ActionMenuDivider
import com.theoriacodex.app.ui.components.ActionMenuFollowUpRow
import com.theoriacodex.app.ui.components.ActionMenuHeader
import com.theoriacodex.app.ui.components.ActionMenuRow
import com.theoriacodex.app.ui.components.ActionMenuSheet
import com.theoriacodex.app.ui.components.ConfirmDialog
import com.theoriacodex.app.ui.components.NameEntryDialog
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

class CodexActionLibrary(
    val codices: List<Codex>,
    val itemCounts: Map<String, Int>,
    val coverCandidates: Map<String, List<CodexCoverCandidate>>,
    val likesCodexId: String,
    val observeOptions: (String) -> Flow<CodexActionOptions>,
    val observeCleaningMatches: (String, List<String>) -> Flow<Map<String, Set<PostId>>> = { _, _ -> flowOf(emptyMap()) },
    val observeCleaningCopies: (String, List<String>) -> Flow<Map<String, Set<PostId>>> = { _, _ -> flowOf(emptyMap()) },
)

class CodexActions(
    val download: (String) -> Unit,
    val share: (String) -> Unit,
    val filterByTag: (String) -> Unit,
    val rename: (String, String) -> Unit,
    val setAutomaticTag: (String, CodexAutomaticTag, Boolean) -> Unit,
    val delete: (String) -> Unit,
    val clean: (String, Set<String>) -> Unit,
    val makeAvailableOffline: ((String) -> Unit)? = null,
    val moreLike: ((Codex) -> Unit)? = null,
    val play: ((String) -> Unit)? = null,
)

internal class CodexActionsState(actionTarget: Codex? = null) {
    var actionTarget by mutableStateOf(actionTarget)
    var autoSaveTarget by mutableStateOf<Codex?>(null)
    var renameTarget by mutableStateOf<Codex?>(null)
    var deleteTarget by mutableStateOf<Codex?>(null)
    var cleaningTargetId by mutableStateOf<String?>(null)

    val isOpen: Boolean
        get() = actionTarget != null || autoSaveTarget != null || renameTarget != null || deleteTarget != null || cleaningTargetId != null
}

@Composable
fun CodexActionsHost(
    codexId: String,
    library: CodexActionLibrary,
    actions: CodexActions,
    onDismissed: () -> Unit,
    shownPosts: List<Post>? = null,
    renameInPlace: Boolean = false,
) {
    val state = remember { CodexActionsState(library.codices.firstOrNull { it.codexId == codexId }) }
    val isOpen = state.isOpen
    LaunchedEffect(isOpen) { if (!isOpen) onDismissed() }
    CodexActionOverlays(library, state, actions, shownPosts, renameInPlace)
}

@Composable
internal fun CodexActionOverlays(
    library: CodexActionLibrary,
    state: CodexActionsState,
    actions: CodexActions,
    shownPosts: List<Post>? = null,
    renameInPlace: Boolean = false,
) {
    val targetId = state.actionTarget?.codexId ?: state.autoSaveTarget?.codexId
    var retry by remember(targetId) { mutableIntStateOf(0) }
    val load = key(targetId, retry) { rememberCodexActionOptions(targetId, library.observeOptions) }
    LaunchedEffect(library.codices) { if (library.codices.none { it.codexId == state.cleaningTargetId }) state.cleaningTargetId = null }
    CodexCleaningOverlay(library, state, actions)
    CodexRenameDialog(state, actions.rename)
    CodexDeleteConfirmation(state, library.likesCodexId, actions.delete)
    state.actionTarget?.let { target ->
        val codex = library.codices.firstOrNull { it.codexId == target.codexId } ?: target
        CodexActionSheet(codex, library, state, actions, shownPosts, renameInPlace)
    }
    CodexAutoSaveOverlay(library, state, actions, load, onRetry = { retry++ })
}

@Composable
private fun CodexActionSheet(
    codex: Codex,
    library: CodexActionLibrary,
    state: CodexActionsState,
    actions: CodexActions,
    shownPosts: List<Post>?,
    renameInPlace: Boolean,
) {
    val isLikesCodex = codex.codexId == library.likesCodexId
    val holdsItems = ProfileLibraryIds.holdsItems(codex.codexId)
    val hasPosts = (library.itemCounts[codex.codexId] ?: 0) > 0
    ActionMenuSheet(onDismiss = { state.actionTarget = null }) {
        CodexActionHeader(codex, library)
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
            hasShownPosts = shownPosts?.isNotEmpty() ?: hasPosts,
            renameInPlace = renameInPlace,
            state = state,
            actions = actions,
        )
    }
}

@Composable
private fun CodexActionHeader(codex: Codex, library: CodexActionLibrary) {
    val itemCount = library.itemCounts[codex.codexId]
    ActionMenuHeader(
        title = codex.name,
        image = { modifier ->
            CodexCoverImage(library.coverCandidates[codex.codexId].orEmpty(), codex.name, modifier) {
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
    state: CodexActionsState,
    actions: CodexActions,
) {
    val close = { state.actionTarget = null }
    actions.play?.let { play -> ActionMenuRow(Icons.Default.PlayArrow, "Play", hasShownPosts) { close(); play(codex.codexId) } }
    ActionMenuRow(Icons.Default.Sell, "Filter by tag", hasPosts) { close(); actions.filterByTag(codex.codexId) }
    actions.moreLike?.let { moreLike ->
        ActionMenuRow(Icons.Default.Recommend, "More like this Codex", hasShownPosts) { close(); moreLike(codex) }
    }
    if (holdsItems) {
        ActionMenuRow(Icons.Default.Share, "Share") { close(); actions.share(codex.codexId) }
        ActionMenuDivider()
        ActionMenuRow(Icons.Default.Download, "Save to device") { close(); actions.download(codex.codexId) }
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
        if (isLikesCodex) state.deleteTarget = codex else actions.delete(codex.codexId)
    }
}

@Composable
private fun CodexCleaningOverlay(library: CodexActionLibrary, state: CodexActionsState, actions: CodexActions) {
    val codices = library.codices
    val target = codices.firstOrNull { it.codexId == state.cleaningTargetId } ?: return
    val comparisonIds = remember(target, codices) { codexCleaningComparisons(target, codices).map(Codex::codexId) }
    val matches by remember(target.codexId, comparisonIds, library.observeCleaningMatches) {
        library.observeCleaningMatches(target.codexId, comparisonIds)
    }.collectAsStateWithLifecycle(emptyMap())
    val isLikesCodex = target.codexId == library.likesCodexId
    val copies by remember(target.codexId, comparisonIds, library.observeCleaningCopies, isLikesCodex) {
        if (isLikesCodex) flowOf(emptyMap()) else library.observeCleaningCopies(target.codexId, comparisonIds)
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
            actions.clean(target.codexId, comparisonIds)
        },
        onReview = rememberCleaningReview(target.codexId.takeUnless { isLikesCodex }) { state.cleaningTargetId = null },
    )
}

@Composable
private fun CodexAutoSaveOverlay(
    library: CodexActionLibrary,
    state: CodexActionsState,
    actions: CodexActions,
    load: CodexActionLoad,
    onRetry: () -> Unit,
) {
    val target = state.autoSaveTarget ?: return
    val codex = library.codices.firstOrNull { it.codexId == target.codexId } ?: target
    CodexAutoSaveSheet(
        codexName = codex.name,
        automaticTags = codex.automaticTags,
        tagOptionsBySource = load.options.tags,
        loading = load.loading,
        failed = load.failed,
        onRetry = onRetry,
        onSetAutomaticTag = { tag, enabled -> actions.setAutomaticTag(codex.codexId, tag, enabled) },
        onDismiss = { state.autoSaveTarget = null },
    )
}

@Composable
private fun CodexRenameDialog(state: CodexActionsState, onRename: (String, String) -> Unit) {
    val codex = state.renameTarget ?: return
    NameEntryDialog(
        title = "Rename Codex",
        initialName = codex.name,
        onDismiss = { state.renameTarget = null },
        onSave = { name ->
            onRename(codex.codexId, name)
            state.renameTarget = null
        },
    )
}

@Composable
private fun CodexDeleteConfirmation(
    state: CodexActionsState,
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
