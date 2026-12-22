package com.theoriacodex.app.codex

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.tags.TagChipRow
import com.theoriacodex.app.tags.TagFilterField
import com.theoriacodex.app.tags.compactTagCount
import com.theoriacodex.app.tags.normalizedTagFilterText
import com.theoriacodex.app.tags.tagChipChunks
import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import com.theoriacodex.app.ui.undo.UndoAnchor
import com.theoriacodex.app.ui.undo.UndoRow
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CodexTagFilterSheet(filter: CodexTagFilter, onSearchSites: (() -> Unit)?, phraseSearch: PhraseSearch? = null, undo: UndoAnchor? = null, onDismiss: () -> Unit) {
    val text = filter.draft
    val normalized = text.normalizedTagFilterText()
    val tags = remember(filter.index, filter.selected) { filter.tags }
    val shown = remember(tags, normalized) { if (normalized.isEmpty()) tags else tags.filter { normalized in it.key || normalized in it.tag.normalizedTagFilterText() } }
    val focus = remember { FocusRequester() }
    val phrase = text.trim().takeIf { phraseSearch != null && it.isNotEmpty() }
    val applyPhrase = {
        if (phrase != null) phraseSearch?.onApply(phrase)
        onDismiss()
    }
    ExpandedBottomSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TagFilterField(text, filter.onDraftChange, Modifier.weight(1f).focusRequester(focus), onSearch = applyPhrase.takeIf { phraseSearch != null })
                onSearchSites?.let { search -> TextButton(onClick = search) { Text("Search sites") } }
            }
            undo?.let { UndoRow(it, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) }
            CodexTagFilterList(shown, filter, emptyText = if (tags.isEmpty()) "No tags" else "No matching tags", phrase, applyPhrase)
        }
    }
    if (filter.focusOnOpen) LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun CodexTagFilterList(tags: List<CodexTag>, filter: CodexTagFilter, emptyText: String, phrase: String? = null, onPhrase: () -> Unit = {}) {
    val rows = remember(tags) { tags.tagChipChunks() }
    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        phrase?.let { typed -> item(key = "phrase") { PhraseChip(typed, selected = false, onClick = onPhrase) } }
        if (rows.isEmpty() && phrase == null) {
            item(key = "empty") {
                Text(
                    emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
        }
        items(rows.size, key = { "tag:${rows[it].first().key}" }) { index ->
            TagChipRow {
                rows[index].forEach { tag ->
                    FilterChip(
                        selected = tag.key in filter.selected,
                        onClick = { filter.toggle(tag.key) },
                        label = { Text(tag.tag) },
                        trailingIcon = {
                            Text(
                                compactTagCount(tag.count),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }
        }
    }
}

internal enum class CodexTagSheet { Filter, SearchSites }

@Composable
internal fun CodexTagSheets(
    filter: CodexTagFilter,
    codexName: String,
    availableSources: Set<SourceKey>,
    onSearch: ((SourceKey, Query) -> Unit)?,
    phraseSearch: PhraseSearch? = null,
    memberPosts: List<Post>? = filter.posts,
    undo: UndoAnchor? = null,
) {
    val onSheetChange = filter.onSheetChange
    when (filter.sheet.takeIf { filter.known }) {
        null -> Unit
        CodexTagSheet.Filter ->
            CodexTagFilterSheet(filter, onSearch?.let { { onSheetChange(CodexTagSheet.SearchSites) } }, phraseSearch, undo) { onSheetChange(null) }
        CodexTagSheet.SearchSites -> {
            val search = onSearch ?: return
            val source = filter.index?.source
            val targetPosts = memberPosts ?: source?.posts
            val options by produceState<CodexSiteSearchOptions?>(null, source, targetPosts, availableSources) {
                value = if (source != null && targetPosts != null) {
                    withContext(Dispatchers.Default) { codexSiteSearchOptions(source, availableSources, targetPosts) }
                } else {
                    value
                }
            }
            options?.let { built ->
                CodexTagSearchSheet(
                    codexName, built.sources, built.terms,
                    onDismiss = { onSheetChange(null) },
                    onSearch = { chosen, query -> onSheetChange(null); search(chosen, query) },
                    seeds = filter.searchSeeds,
                    enabled = filter.canSearchSitesWith(built, memberPosts),
                )
            }
        }
    }
}

internal class CodexSiteSearchOptions(
    val sources: List<CodexSearchSourceOption>,
    val terms: Map<SourceKey, CodexSearchTerms>,
    val builtFor: CodexSourceTags,
    val posts: List<Post> = builtFor.posts,
)

internal fun codexSiteSearchOptions(
    built: CodexSourceTags,
    availableSources: Set<SourceKey>,
    posts: List<Post> = built.posts,
): CodexSiteSearchOptions {
    val sources = codexSearchSourceOptions(posts, availableSources)
    return CodexSiteSearchOptions(sources, sources.associate { it.source to codexSearchTerms(posts, it.source) }, built, posts)
}
