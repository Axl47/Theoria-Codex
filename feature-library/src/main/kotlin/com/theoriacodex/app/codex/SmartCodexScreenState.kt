package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.apply
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class CodexSmartMode(val rule: SmartCodexRule?, val library: List<Post>, val onEdit: (SmartRuleEdit) -> Unit)

class SmartCodexEntries(val offerSave: Boolean, val lookAlikesReady: Boolean, val onCreate: (SmartCodexRule, String) -> Unit)

internal data class SmartCodexDraft(val rule: SmartCodexRule, val name: String)

class SmartCodexMembersState(val members: List<Post>?, val message: String?)

class SmartRuleEdits(private val stored: () -> SmartRule?) {
    private val pending = mutableStateListOf<Pending>()
    private val writes = Mutex()

    fun shown(stored: SmartRule?): SmartCodexRule? {
        val rule = (stored as? SmartRule.Readable)?.rule ?: return null
        return pending.fold(rule) { current, entry -> current.apply(entry.edit) }
    }

    fun retire() {
        val rule = (stored() as? SmartRule.Readable)?.rule ?: return
        var applied = rule
        var held = 0
        pending.takeWhile { it.written }.forEachIndexed { index, entry ->
            applied = applied.apply(entry.edit)
            if (applied == rule) held = index + 1
        }
        repeat(held) { pending.removeAt(0) }
    }

    suspend fun send(edit: SmartRuleEdit, write: suspend (SmartRuleEdit) -> Boolean): Boolean {
        val entry = Pending(edit)
        pending += entry
        var written = false
        try {
            written = writes.withLock { runCatchingPreservingCancellation { write(edit) }.getOrDefault(false) }
        } finally {
            val index = pending.indexOf(entry)
            when {
                index < 0 -> Unit
                written -> pending[index] = Pending(edit, written = true)
                else -> pending.removeAt(index)
            }
            retire()
        }
        return written
    }

    private class Pending(val edit: SmartRuleEdit, val written: Boolean = false)
}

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
    val lookAlikes by produceState<LookAlikes>(LookAlikes.Pending, rule.lookAlike, library, ready, predictions, scope) {
        val anchor = rule.lookAlike
        value = if (anchor == null || library == null) LookAlikes.Pending else LookAlikes.Done(lookAlikeIds(likeness, anchor, library, scope, predictions))
    }
    if (library == null) return SmartCodexMembersState(null, null)
    val found = (lookAlikes as? LookAlikes.Done)?.ids
    if (rule.lookAlike != null && lookAlikes is LookAlikes.Done && found == null) {
        return SmartCodexMembersState(emptyList(), "Picture matching isn't ready yet")
    }
    val members = remember(library, rule, index, found) { smartCodexMembers(library, rule, index, found) }
    return SmartCodexMembersState(members, null)
}

private sealed interface LookAlikes {
    data object Pending : LookAlikes
    data class Done(val ids: Set<PostId>?) : LookAlikes
}

fun FeedFabRestoreState.withSmartRule(rule: SmartCodexRule?): FeedFabRestoreState = if (rule == null) this else copy(
    animatedOnly = rule.animatedOnly,
    source = rule.source?.id,
    language = rule.language.name,
    fullColorOnly = rule.fullColorOnly,
)

fun FeedFabRestoreState.smartFiltersEdit(rule: SmartCodexRule): SmartRuleEdit.SetFilters? {
    val edit = SmartRuleEdit.SetFilters(
        animatedOnly = animatedOnly,
        source = source?.let(SourceKey::parse),
        language = CodexLanguageFilter.entries.firstOrNull { it.name == language } ?: CodexLanguageFilter.ANY,
        fullColorOnly = fullColorOnly,
    )
    return edit.takeUnless { rule.apply(it) == rule }
}

fun FeedFabRestoreState.smartViewState(): FeedFabRestoreState =
    FeedFabRestoreState(sortMode = sortMode, durationMinBucket = durationMinBucket, durationMaxBucket = durationMaxBucket)
