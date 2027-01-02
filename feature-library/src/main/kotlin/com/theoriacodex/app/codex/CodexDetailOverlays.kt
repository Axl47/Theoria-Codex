package com.theoriacodex.app.codex

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.media.AnimatedDurationRange
import com.theoriacodex.app.ui.components.FeedPostActionSheet
import com.theoriacodex.app.ui.components.ProvidePostActions
import com.theoriacodex.app.ui.components.NameEntryDialog
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.StateFlow

@Stable
internal class CodexDetailOverlays {
    var actionPost by mutableStateOf<Post?>(null)
    var filterSheet by mutableStateOf(false)
    var smartDraft by mutableStateOf<SmartCodexDraft?>(null)

    fun covers(): Boolean = filterSheet || actionPost != null || smartDraft != null
}

@Composable
internal fun CodexDetailOverlays.FilterSheet(
    codexId: String,
    filters: CodexCollectionFilters,
    sourceOptions: List<SourceKey>,
    supportsLanguage: Boolean,
    supportsFullColor: Boolean,
    onFiltersChange: (CodexCollectionFilters) -> Unit,
    onReset: () -> Unit,
    customFilters: (@Composable (() -> Unit) -> Unit)?,
) {
    if (!filterSheet) return
    CodexFilterSheet(
        filters, sourceOptions, supportsLanguage, supportsFullColor, onFiltersChange, onReset, { filterSheet = false },
        customFilters?.let { content -> ({ content { filterSheet = false } }) }, CodexUndoAnchors.detail(codexId),
    )
}

internal class CodexPostSheetActions(
    val onGoToSearch: (() -> Unit)?,
    val onSavePostToDevice: (Post) -> Unit,
    val onAddToAnotherCodex: (Post) -> Unit,
    val onRemove: ((Post) -> Unit)?,
    val onShowRelated: ((Post) -> Unit)?,
)

@Composable
internal fun CodexPostOverlays(
    overlays: CodexDetailOverlays,
    actions: CodexPostSheetActions,
    smartEntries: SmartCodexEntries?,
    predictedTags: StateFlow<PredictedTagIndex>,
) {
    overlays.actionPost?.let { post ->
        ProvidePostActions(saveToCodex = actions.onAddToAnotherCodex) {
            FeedPostActionSheet(
                post, { overlays.actionPost = null }, actions.onGoToSearch, actions.onSavePostToDevice,
                saveToCodexLabel = "Add to another Codex",
                onRemoveFromCodex = actions.onRemove?.let { remove -> { remove(post) } },
                onShowRelated = actions.onShowRelated?.let { show -> { show(post) } },
                onLookAlikes = smartEntries?.lookAlikeEntry(post, predictedTags) { overlays.smartDraft = it },
            )
        }
    }
    val draft = overlays.smartDraft ?: return
    NameEntryDialog(
        title = "New Smart Codex",
        initialName = draft.name,
        onDismiss = { overlays.smartDraft = null },
        onSave = { name ->
            overlays.smartDraft = null
            smartEntries?.onCreate?.invoke(draft.rule, name)
        },
    )
}

internal fun SmartCodexEntries.saveChip(filters: CodexCollectionFilters, tags: CodexTagFilter, draft: (SmartCodexDraft) -> Unit): CodexActionChip? {
    val rule = SmartCodexRule(tags.selected, filters.animatedOnly, filters.source, filters.language, filters.fullColorOnly)
    if (!offerSave || rule == SmartCodexRule()) return null
    val name = (tags.selectedTags + codexFilterLabels(filters.copy(animatedDurationRange = AnimatedDurationRange.Full), false)).joinToString(" · ")
    return CodexActionChip("save-smart", "Smart Codex", Icons.Default.AutoAwesome, { draft(SmartCodexDraft(rule, name)) })
}

@Composable
private fun SmartCodexEntries.lookAlikeEntry(post: Post, predicted: StateFlow<PredictedTagIndex>, draft: (SmartCodexDraft) -> Unit): (() -> Unit)? {
    val analysed = predicted.collectAsStateWithLifecycle().value[post.id] != null
    if (!lookAlikesReady || !analysed) return null
    return { draft(SmartCodexDraft(SmartCodexRule(lookAlike = post.id), "Look-alikes")) }
}
