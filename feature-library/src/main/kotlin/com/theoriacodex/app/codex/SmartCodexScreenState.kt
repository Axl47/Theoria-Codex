package com.theoriacodex.app.codex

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
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.StateFlow

class CodexSmartMode(val rule: SmartCodexRule?, val library: List<Post>, val onEdit: (SmartRuleEdit) -> Unit)

class SmartCodexEntries(val offerSave: Boolean, val lookAlikesReady: Boolean, val onCreate: (SmartCodexRule, String) -> Unit)

@Composable
internal fun rememberRuleUndo(codexId: String): (String, () -> Unit) -> Unit {
    val slot = LocalUndoSlot.current
    return { label, restore -> slot.offer(slot.scope, UndoOffer(label, CodexUndoAnchors.detail(codexId)) { restore() }) }
}

internal fun CodexSmartMode.tagSelection(aliases: List<List<CreatorProfile>>, offerUndo: (String, () -> Unit) -> Unit): CodexTagSelection {
    val stored = rule?.tags.orEmpty()
    val shown = stored.map(aliases::currentTagKey).distinct()
    val clear = {
        stored.forEach { onEdit(SmartRuleEdit.RemoveTag(it)) }
        offerUndo("Cleared tags") { stored.forEach { onEdit(SmartRuleEdit.AddTag(it)) } }
    }
    return CodexTagSelection(shown, clear) { next ->
        val removed = shown - next.toSet()
        stored.filter { aliases.currentTagKey(it) in removed }.forEach { onEdit(SmartRuleEdit.RemoveTag(it)) }
        (next - shown.toSet()).forEach { onEdit(SmartRuleEdit.AddTag(it)) }
    }
}

@Composable
internal fun CodexSmartMode?.resetWithUndo(
    codexId: String,
    view: FeedFabRestoreState,
    onViewChange: (FeedFabRestoreState) -> Unit,
    reset: () -> Unit,
): () -> Unit {
    val offerUndo = rememberRuleUndo(codexId)
    val latestRule by rememberUpdatedState(this?.rule)
    val latestView by rememberUpdatedState(view)
    val changeView by rememberUpdatedState(onViewChange)
    val before = this?.rule?.takeIf { it.filterRestores(SmartCodexRule()).isNotEmpty() } ?: return reset
    return {
        reset()
        offerUndo("Cleared filters") {
            val chosenSince = latestRule ?: before
            if (latestView.withViewDefaults() == latestView) changeView(latestView.withDurations(view))
            before.filterRestores(chosenSince).forEach(onEdit)
        }
    }
}

private fun SmartCodexRule.filterRestores(current: SmartCodexRule): List<SmartRuleEdit> = listOfNotNull(
    SmartRuleEdit.SetAnimatedOnly(true).takeIf { animatedOnly },
    SmartRuleEdit.SetSource(source).takeIf { source != null && (current.source == null || current.source == source) },
    SmartRuleEdit.SetLanguage(language).takeIf { language != CodexLanguageFilter.ANY && (current.language == CodexLanguageFilter.ANY || current.language == language) },
    SmartRuleEdit.SetFullColorOnly(true).takeIf { fullColorOnly },
)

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
