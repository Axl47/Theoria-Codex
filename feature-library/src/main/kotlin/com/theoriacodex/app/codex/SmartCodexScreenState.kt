package com.theoriacodex.app.codex

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.app.ui.undo.UndoOffer
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.apply
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.StateFlow

class CodexSmartMode(val rule: SmartCodexRule?, val library: List<Post>, val onEdit: (SmartRuleEdit) -> Unit)

class SmartCodexEntries(val offerSave: Boolean, val lookAlikesReady: Boolean, val onCreate: (SmartCodexRule, String) -> Unit)

internal class SmartRuleUndo(
    val smart: CodexSmartMode,
    val aliases: List<List<CreatorProfile>>,
    private val library: CodexLibraryFilters,
    private val latestRule: () -> SmartCodexRule?,
    private val offerUndo: (String, () -> Unit) -> Unit,
) {
    fun cleared(label: String, edits: List<SmartRuleEdit>, restoreView: () -> Unit = {}) = offer(label, edits, restoreView) { _, _ -> true }

    fun changed(label: String, edits: List<SmartRuleEdit>, tags: List<CodexTag> = emptyList()) = offer(label, edits) { restore, after -> !restore.staysOnOffer(after, tags) }

    private fun offer(label: String, edits: List<SmartRuleEdit>, restoreView: () -> Unit = {}, needsUndo: (SmartRuleEdit, SmartCodexRule) -> Boolean) {
        val before = smart.rule ?: return
        val after = edits.fold(before, SmartCodexRule::apply)
        if (before.restores(after, current = after).none { needsUndo(it, after) }) return
        offerUndo(label) {
            restoreView()
            before.restores(after, current = latestRule() ?: after).forEach(smart.onEdit)
        }
    }

    private fun SmartRuleEdit.staysOnOffer(after: SmartCodexRule, tags: List<CodexTag>): Boolean = when (this) {
        is SmartRuleEdit.AddTag -> aliases.currentTagKey(key).let { current -> tags.any { it.key == current } }
        is SmartRuleEdit.SetAnimatedOnly -> true
        is SmartRuleEdit.SetSource -> source in library.sources
        is SmartRuleEdit.SetLanguage -> library.language || after.language != CodexLanguageFilter.ANY
        is SmartRuleEdit.SetFullColorOnly -> library.fullColor
        is SmartRuleEdit.SetLookAlike, is SmartRuleEdit.RemoveTag -> false
    }
}

private fun SmartCodexRule.restores(after: SmartCodexRule, current: SmartCodexRule): List<SmartRuleEdit> =
    (tags - after.tags.toSet()).map(SmartRuleEdit::AddTag) + listOfNotNull(
        SmartRuleEdit.SetAnimatedOnly(true).takeIf { animatedOnly && !after.animatedOnly },
        SmartRuleEdit.SetSource(source).takeIf { source != null && source != after.source && current.source in setOf(source, after.source) },
        SmartRuleEdit.SetLanguage(language)
            .takeIf { language != CodexLanguageFilter.ANY && language != after.language && current.language in setOf(language, after.language) },
        SmartRuleEdit.SetFullColorOnly(true).takeIf { fullColorOnly && !after.fullColorOnly },
        SmartRuleEdit.SetLookAlike(lookAlike).takeIf { lookAlike != after.lookAlike },
    )

@Composable
internal fun CodexSmartMode.rememberRuleUndo(codexId: String, library: CodexLibraryFilters): SmartRuleUndo {
    val slot = LocalUndoSlot.current
    val latestRule by rememberUpdatedState(rule)
    return SmartRuleUndo(this, LocalCodexCreatorAliases.current, library, { latestRule }) { label, restore ->
        slot.offer(slot.scope, UndoOffer(label, CodexUndoAnchors.detail(codexId)) { restore() })
    }
}

internal fun SmartRuleUndo.tagSelection(): CodexTagSelection {
    val stored = smart.rule?.tags.orEmpty()
    val shown = stored.map(aliases::currentTagKey).distinct()
    val clear = {
        val edits = stored.map(SmartRuleEdit::RemoveTag)
        edits.forEach(smart.onEdit)
        cleared("Cleared tags", edits)
    }
    return CodexTagSelection(shown, clear) { next, tags ->
        val removed = shown - next.toSet()
        val edits = stored.filter { aliases.currentTagKey(it) in removed }.map(SmartRuleEdit::RemoveTag) +
            (next - shown.toSet()).map(SmartRuleEdit::AddTag)
        edits.forEach(smart.onEdit)
        changed("Removed tag", edits, tags)
    }
}

internal fun SmartRuleUndo.lookAlikeChip(): CodexActionChip? = smart.rule?.lookAlike?.let {
    val edit = SmartRuleEdit.SetLookAlike(null)
    CodexActionChip("look-alikes", "Look-alikes", Icons.Default.ImageSearch, { smart.onEdit(edit); changed("Removed look-alikes", listOf(edit)) }, closes = true)
}

internal fun SmartRuleUndo?.changeFilters(view: FeedFabRestoreState, onViewChange: (FeedFabRestoreState) -> Unit) {
    onViewChange(view)
    this?.smart?.rule?.let { changed("Removed filter", view.smartFilterEdits(it)) }
}

@Composable
internal fun SmartRuleUndo?.resetWithUndo(
    view: FeedFabRestoreState,
    onViewChange: (FeedFabRestoreState) -> Unit,
    reset: () -> Unit,
): () -> Unit {
    val latestView by rememberUpdatedState(view)
    val changeView by rememberUpdatedState(onViewChange)
    val rule = this?.smart?.rule ?: return reset
    return {
        reset()
        cleared("Cleared filters", FeedFabRestoreState().smartFilterEdits(rule)) {
            if (latestView.withViewDefaults() == latestView) changeView(latestView.withDurations(view))
        }
    }
}

internal data class SmartCodexDraft(val rule: SmartCodexRule, val name: String)

class SmartCodexMembersState(val members: List<Post>?, val message: String?)

@Composable
fun rememberSmartCodexMembers(
    library: List<Post>?,
    rule: SmartCodexRule?,
    predicted: StateFlow<PredictedTagIndex>,
    likeness: PictureLikeness,
    scope: LibraryScope,
): SmartCodexMembersState {
    if (rule == null) return SmartCodexMembersState(emptyList(), "This Smart Codex's rule can't be read")
    val index = if (rule.tags.isEmpty()) null else rememberCodexTagIndex(library, predicted)
    val ready by likeness.ready.collectAsStateWithLifecycle()
    val predictions by predicted.collectAsStateWithLifecycle()
    val revision by likeness.revision.collectAsStateWithLifecycle()
    val lookAlikes by produceState<LookAlikes?>(null, rule, library, index, ready, predictions, scope, revision) {
        value = library?.let { smartLookAlikes(likeness, rule, it, index, scope, predictions) }
    }
    if (library == null) return SmartCodexMembersState(null, null)
    val unmatched = when (lookAlikes.takeIf { rule.lookAlike != null }) {
        LookAlikes.NotReady -> "Picture matching isn't ready yet"
        LookAlikes.Failed -> "Picture matching failed"
        is LookAlikes.Found, null -> null
    }
    if (unmatched != null) return SmartCodexMembersState(emptyList(), unmatched)
    val members = remember(library, rule, index, lookAlikes) { smartCodexMembers(library, rule, index, lookAlikes) }
    return SmartCodexMembersState(members, null)
}

fun FeedFabRestoreState.withSmartRule(rule: SmartCodexRule?): FeedFabRestoreState = if (rule == null) this else copy(
    animatedOnly = rule.animatedOnly,
    source = rule.source?.id,
    language = rule.language.name,
    fullColorOnly = rule.fullColorOnly,
)

fun FeedFabRestoreState.smartFilterEdits(rule: SmartCodexRule): List<SmartRuleEdit> {
    val language = CodexLanguageFilter.entries.firstOrNull { it.name == language } ?: CodexLanguageFilter.ANY
    val source = source?.let(SourceKey::parse)
    return listOfNotNull(
        SmartRuleEdit.SetAnimatedOnly(animatedOnly).takeIf { animatedOnly != rule.animatedOnly },
        SmartRuleEdit.SetSource(source).takeIf { source != rule.source },
        SmartRuleEdit.SetLanguage(language).takeIf { language != rule.language },
        SmartRuleEdit.SetFullColorOnly(fullColorOnly).takeIf { fullColorOnly != rule.fullColorOnly },
    )
}

fun FeedFabRestoreState.smartViewState(): FeedFabRestoreState =
    FeedFabRestoreState(sortMode = sortMode, durationMinBucket = durationMinBucket, durationMaxBucket = durationMaxBucket)
