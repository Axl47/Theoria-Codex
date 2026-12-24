package com.theoriacodex.app.codex

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Style
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.navigation.LocalTriageOpener
import com.theoriacodex.app.ui.navigation.TriageMode
import com.theoriacodex.app.ui.navigation.TriageOpener
import com.theoriacodex.app.ui.navigation.TriageRequest
import com.theoriacodex.app.ui.navigation.TriageSeed
import com.theoriacodex.app.ui.navigation.rememberTriageAction
import com.theoriacodex.app.ui.components.SortDirectionMark
import com.theoriacodex.app.ui.components.SortMenu
import com.theoriacodex.app.ui.components.SortOption
import com.theoriacodex.app.ui.components.label
import com.theoriacodex.app.ui.components.labelOf
import com.theoriacodex.data.repository.CodexPostSortKey
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.next
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.CREATOR_KEY_PREFIX
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

internal class CodexDetailChips(
    val sortMode: CodexSortMode,
    val sortOptions: List<SortOption<CodexPostSortKey>>,
    val onSortChange: (CodexSortMode) -> Unit,
    val tagFilter: CodexTagFilter,
    val onTriage: (() -> Unit)?,
    val onSortUnfiled: (() -> Unit)? = null,
    val actionChips: List<CodexActionChip> = emptyList(),
    val phraseSearch: PhraseSearch? = null,
)

class CodexActionChip(val key: String, val label: String, val icon: ImageVector, val onClick: () -> Unit, val closes: Boolean = false)

internal class CodexTagSelection(val selected: List<String>, val onClear: () -> Unit, val onChange: (List<String>, List<CodexTag>) -> Unit)

internal class CodexTagFilter(
    val index: CodexTagIndex?,
    val selected: List<String>,
    val onSelectedChange: (List<String>) -> Unit,
    val sheet: CodexTagSheet?,
    val onSheetChange: (CodexTagSheet?) -> Unit,
    val focusOnOpen: Boolean = false,
    val searchLabel: String = "Search",
    val openFocused: () -> Unit = { onSheetChange(CodexTagSheet.Filter) },
    val posts: List<Post>? = null,
    val draft: String = "",
    val onDraftChange: (String) -> Unit = {},
    val onClear: () -> Unit = { onSelectedChange(emptyList()) },
) {
    val known: Boolean get() = index != null
    val ready: Boolean get() = known || selected.isEmpty()
    val current: Boolean get() = index != null && posts != null && index.source.covers(posts)
    val tags: List<CodexTag> get() = index?.let { known -> known.missing(selected).let { gone -> if (gone.isEmpty()) known.tags else known.tags + gone } }.orEmpty()
    val chipTags: List<CodexTag> get() = index?.chipTags.orEmpty()
    val selectedTags: List<String> get() = selected.map { key -> index?.label(key) ?: key }
    val searchSeeds: List<CodexSearchSeed> get() = selected.map { key ->
        val creator = key.removePrefix(CREATOR_KEY_PREFIX).takeIf { it != key } ?: return@map CodexSearchSeed(key)
        val aliases = index?.source?.aliases.orEmpty()
        val group = aliases.firstOrNull { members -> aliases.creatorKey(members.first()).key == creator }
        CodexSearchSeed(normalizeMatchToken(index?.label(key) ?: key), group?.creatorNames())
    }

    fun toggle(key: String) = onSelectedChange(if (key in selected) selected - key else selected + key)
}

internal class CodexSearchSeed(val key: String, val creatorNames: Map<SourceKey, Set<String>>? = null)

private fun List<CreatorProfile>.creatorNames(): Map<SourceKey, Set<String>> = groupBy(CreatorProfile::source) { member ->
    listOfNotNull(member.displayName, member.uploadsQuery?.takeIf(String::isNotBlank)).map(::normalizeMatchToken)
}.mapValues { (_, names) -> names.flatten().toSet() }

internal fun CodexTagFilter.canSearchSitesWith(
    options: CodexSiteSearchOptions,
    memberPosts: List<Post>? = posts,
): Boolean = current && options.builtFor === index?.source && memberPosts != null && options.posts == memberPosts

@Composable
internal fun rememberCodexTagFilter(
    stateKey: String,
    posts: List<Post>?,
    predicted: StateFlow<PredictedTagIndex>,
    searchLabel: String = "Search",
    selecting: Boolean = false,
    sheetRequested: Boolean,
    bound: CodexTagSelection? = null,
    onSheetRequestHandled: () -> Unit,
): CodexTagFilter {
    val index = rememberCodexTagIndex(posts, predicted)
    var transient by rememberSaveable(stateKey, saver = TagKeysSaver) { mutableStateOf(emptyList()) }
    val keys = bound?.selected ?: transient
    var sheet by rememberSaveable { mutableStateOf<CodexTagSheet?>(null) }
    var focusOnOpen by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(stateKey) { mutableStateOf("") }
    val openFocused = { sheet = CodexTagSheet.Filter; focusOnOpen = true }
    LaunchedEffect(selecting) { if (selecting) sheet = null }
    LaunchedEffect(sheet) { if (sheet != CodexTagSheet.Filter) draft = "" }
    LaunchedEffect(sheetRequested) {
        if (sheetRequested) {
            if (!selecting) openFocused()
            onSheetRequestHandled()
        }
    }
    return CodexTagFilter(
        index, keys, { next -> if (bound == null) transient = next else bound.onChange(next, index?.tags.orEmpty()) }, sheet, { next -> sheet = next; focusOnOpen = false }, focusOnOpen,
        searchLabel, openFocused, posts, draft, { draft = it }, bound?.onClear ?: { transient = emptyList() },
    )
}

@Composable
internal fun rememberCodexTagIndex(posts: List<Post>?, predicted: StateFlow<PredictedTagIndex>): CodexTagIndex? {
    val predictions by predicted.collectAsStateWithLifecycle()
    val aliases = LocalCodexCreatorAliases.current
    val source by produceState<CodexSourceTags?>(null, posts, aliases) {
        value = posts?.let { loaded ->
            value?.takeIf { it.aliases == aliases && it.covers(loaded) } ?: withContext(Dispatchers.Default) { CodexSourceTags(loaded, aliases, value) }
        }
    }
    val index by produceState<CodexTagIndex?>(null, source, predictions) {
        value = source?.let { built -> withContext(Dispatchers.Default) { CodexTagIndex(built, predictions) } }
    }
    return index
}

private val TagKeysSaver = Saver<MutableState<List<String>>, ArrayList<String>>(
    save = { ArrayList(it.value) },
    restore = { mutableStateOf(it) },
)

@Composable
internal fun rememberCodexTriageAction(codexId: String, real: Boolean, seed: TriageSeed): (() -> Unit)? {
    val mode = if (ProfileLibraryIds.isLikes(codexId)) TriageMode.Browse else TriageMode.RemoveFromCodex()
    val request = TriageRequest.codex(codexId, mode)
    return rememberTriageAction(request.source, request.feedKey.takeIf { real }, seed, request.mode)
}

@Composable
internal fun rememberSortUnfiledAction(codexId: String, likes: List<Post>): (() -> Unit)? {
    val opener = LocalTriageOpener.current
    val filed = LocalCodexPostIds.current.value
    val unfiled = remember(codexId, likes, filed) {
        if (ProfileLibraryIds.isLikes(codexId)) unfiledLikes(likes, filed) else emptyList()
    }
    return remember(opener, codexId, unfiled) {
        if (opener === TriageOpener.None || unfiled.isEmpty()) null
        else ({ opener.openTriage(TriageRequest.codex(codexId, TriageMode.Browse), TriageSeed.Unfiltered.copy(posts = unfiled, leavesSkippedUnfiled = true)) })
    }
}

internal fun codexSortOptions(
    hasAnimatedPosts: Boolean,
    current: CodexSortMode,
    usageSorts: Boolean = true,
): List<SortOption<CodexPostSortKey>> = CodexPostSortOptions.filter { option ->
    val shown = (hasAnimatedPosts || option.key != CodexPostSortKey.LENGTH) &&
        (usageSorts || option.key != CodexPostSortKey.WATCH_TIME && option.key != CodexPostSortKey.OPENS)
    shown || option.key == current.choice.key
}

@Composable
internal fun CodexDetailChipRow(chips: CodexDetailChips, modifier: Modifier = Modifier) {
    val filter = chips.tagFilter
    LazyRow(
        modifier = modifier.fillMaxWidth().testTag("codex-chip-row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "search") { CodexTagFilterChip(filter) }
        val phrase = chips.phraseSearch?.takeIf { it.applied }
        if (phrase != null) {
            item(key = "phrase") { PhraseChip(phrase.phrase.orEmpty(), selected = true, onClick = phrase.onClear) }
        } else {
            item(key = "sort") { CodexSortChip(chips.sortMode, chips.sortOptions, chips.onSortChange) }
        }
        items(chips.actionChips, key = { "action:${it.key}" }) { chip ->
            AssistChip(
                onClick = chip.onClick,
                label = { Text(chip.label) },
                leadingIcon = { Icon(chip.icon, contentDescription = null, Modifier.size(18.dp)) },
                trailingIcon = if (chip.closes) ({ Icon(Icons.Default.Close, contentDescription = "Remove", Modifier.size(18.dp)) }) else null,
            )
        }
        chips.onTriage?.let { triage ->
            item(key = "triage") {
                AssistChip(
                    onClick = triage,
                    label = { Text("Swipe") },
                    leadingIcon = { Icon(Icons.Default.Style, contentDescription = null, Modifier.size(18.dp)) },
                )
            }
        }
        chips.onSortUnfiled?.let { sort ->
            item(key = "sort-unfiled") {
                AssistChip(
                    onClick = sort,
                    label = { Text("Sort unfiled") },
                    leadingIcon = { Icon(Icons.Default.CollectionsBookmark, contentDescription = null, Modifier.size(18.dp)) },
                )
            }
        }
        items(filter.chipTags.take(CODEX_TAG_CHIP_LIMIT), key = { "tag:${it.key}" }) { tag ->
            FilterChip(
                selected = tag.key in filter.selected,
                onClick = { filter.toggle(tag.key) },
                label = { Text(tag.tag) },
            )
        }
    }
}

@Composable
private fun CodexTagFilterChip(filter: CodexTagFilter) {
    val selectedTags = filter.selectedTags
    if (selectedTags.isEmpty()) {
        CodexSearchChip(filter.searchLabel, filter.openFocused)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilterChip(
            selected = true,
            onClick = filter.openFocused,
            label = {
                Text(
                    selectedTags.joinToString(", "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 200.dp),
                )
            },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, Modifier.size(18.dp)) },
        )
        IconButton(onClick = filter.onClear) {
            Icon(Icons.Default.Close, contentDescription = "Clear tags", Modifier.size(18.dp))
        }
    }
}

@Composable
private fun CodexSortChip(sortMode: CodexSortMode, options: List<SortOption<CodexPostSortKey>>, onSortChange: (CodexSortMode) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val direction = sortMode.choice.direction
    Box {
        AssistChip(
            onClick = { expanded = true },
            label = { Text(CodexPostSortOptions.labelOf(sortMode.choice.key)) },
            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort", modifier = Modifier.size(18.dp)) },
            trailingIcon = direction?.let { { SortDirectionMark(it) } },
            modifier = Modifier.semantics { direction?.let { stateDescription = it.label } },
        )
        SortMenu(
            expanded = expanded,
            onDismiss = { expanded = false },
            options = options,
            choice = sortMode.choice,
            onPick = { key -> onSortChange(CodexSortMode.entries.next(sortMode, key)) },
        )
    }
}
