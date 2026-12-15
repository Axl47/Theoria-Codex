package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.StateFlow

class CodexSmartMode(val rule: SmartCodexRule?, val library: List<Post>, val onEdit: (SmartRuleEdit) -> Unit)

class SmartCodexEntries(val offerSave: Boolean, val lookAlikesReady: Boolean, val onCreate: (SmartCodexRule, String) -> Unit)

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
    val lookAlikes by produceState<LookAlikes>(LookAlikes.Pending, rule, library, index, ready, predictions, scope, revision) {
        value = if (rule.lookAlike == null || library == null) {
            LookAlikes.Pending
        } else {
            LookAlikes.Done(smartLookAlikes(likeness, rule, library, index, scope, predictions))
        }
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
