package com.theoriacodex.app.tags

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import com.theoriacodex.app.ui.components.FoldHeader
import com.theoriacodex.app.ui.components.fadeOutAtEnd
import com.theoriacodex.app.ui.components.windowIsSidewaysPhone
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.IconButton
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.theoriacodex.app.post.PostTagSelection
import com.theoriacodex.domain.model.Query
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import com.theoriacodex.app.search.alternativesText
import com.theoriacodex.app.search.label
import com.theoriacodex.app.search.searchTermChipLabel
import com.theoriacodex.app.search.state.SearchDraftReducer
import com.theoriacodex.app.source.displayName
import com.theoriacodex.data.repository.FavoriteTagEntry
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.isSavedTag
import com.theoriacodex.domain.tags.savedTagKeys
import com.theoriacodex.domain.tags.seriesTitleTerms

class PostTagSheetExtras(
    val tagsInitiallyCollapsed: Boolean,
    val scrollToAfterTags: Boolean = false,
    val scrollToKey: Any? = null,
    val filterBehindIcon: Boolean = false,
    val afterTags: LazyListScope.() -> Unit = {},
    val onFork: ((SearchTerm) -> Unit)? = null,
    val trailActions: (SearchTerm) -> List<TagChipAction> = { emptyList() },
    val levelQuery: Query? = null,
)

@Stable
class PostTagSectionState(tagsCollapsed: Boolean) {
    internal var tagsCollapsed by mutableStateOf(tagsCollapsed)
    internal var expandedGroups by mutableStateOf(emptySet<String>())
    internal val filter = TagFilterState()
    internal var list: LazyListState? = null
    internal var targetTerm by mutableStateOf<SearchTerm?>(null)
    internal var pendingSwitch by mutableStateOf<PendingSourceSwitch?>(null)
}

internal class TagFilterState {
    var text by mutableStateOf("")
    var open by mutableStateOf(false)
    var focus by mutableStateOf(false)
}

@Composable
fun PostTagActionSection(
    post: Post,
    header: @Composable () -> Unit = {},
    footer: @Composable () -> Unit = {},
    loading: Boolean = false,
    tagVideoCountProvider: (SourceKey, String) -> Int? = LocalPostTagCounts.current.videoCount,
    fetchTagVideoCounts: suspend (SourceKey, List<String>) -> Map<String, Int?> = LocalPostTagCounts.current.fetchVideoCounts,
    onAddIncludeTerm: (SearchTerm) -> Boolean = LocalPostTagSearchActions.current.let { actions -> { term -> actions.addInclude(post, term) } },
    onAddExcludeTerm: (SearchTerm) -> Boolean = LocalPostTagSearchActions.current.let { actions -> { term -> actions.addExclude(post, term) } },
    onRemoveIncludeTerm: (SearchTerm) -> Unit = LocalPostTagSearchActions.current.let { actions -> { term -> actions.removeInclude(post, term) } },
    onRemoveExcludeTerm: (SearchTerm) -> Unit = LocalPostTagSearchActions.current.let { actions -> { term -> actions.removeExclude(post, term) } },
    onFavoriteTagLongPress: ((SourceKey, String) -> Unit)? = LocalPostTagSavedTags.current.add,
    draftQuery: Query? = null,
    onSearch: (() -> Unit)? = null,
    sheetExtras: PostTagSheetExtras? = null,
    state: PostTagSectionState = remember(post.id) { PostTagSectionState(sheetExtras?.tagsInitiallyCollapsed == true) },
) {
    val termGroups = remember(post.taxonomy, post.canonicalTags, post.rawTags) { postActionTermGroups(post) }
    val translations = remember(post.taxonomy) { post.tagTranslations() }
    val draft = draftQuery ?: LocalSearchDraftSelection.current.collectAsStateWithLifecycle(initialValue = null).value
    val selection = remember(post.id.source, draft) {
        PostTagSelection(post.id.source, draft?.includeTerms.orEmpty(), draft?.excludeTerms.orEmpty())
    }
    val counts = rememberPostTagCounts(post, termGroups, tagVideoCountProvider, fetchTagVideoCounts)
    val terms = remember(termGroups) { termGroups.flatMap(PostActionTermGroup::terms) }
    val foldsTags = sheetExtras != null && !loading && terms.isNotEmpty()
    val collapsed = foldsTags && state.tagsCollapsed
    val filter = rememberTagFilter(state.filter, termGroups, translations, foldsTags && sheetExtras.filterBehindIcon) { state.tagsCollapsed = false }
    val draftGroups = draft?.effectiveIncludeTermGroups.orEmpty()
    val targetGroup = draftGroups.indexOfFirst { group -> state.targetTerm in group.terms }.takeIf { it >= 0 }
    val searchActions = LocalPostTagSearchActions.current
    val editor = PostTagEditor(
        post, draft, selection, targetGroup,
        onAddInclude = onAddIncludeTerm,
        onAddExclude = onAddExcludeTerm,
        onRemoveInclude = onRemoveIncludeTerm,
        onRemoveExclude = onRemoveExcludeTerm,
        onAddAlternative = { groupIndex, term -> searchActions.addAlternative(post, groupIndex, term) },
        onConfirmSwitch = { state.pendingSwitch = it },
        extras = sheetExtras,
        findSeries = LocalSeriesTitleSearch.current,
        seriesTerms = counts.seriesTerms,
    )

    Column(Modifier.fillMaxWidth()) {
        val listState = remember(state) {
            state.list ?: LazyListState(if (sheetExtras?.scrollToAfterTags == true && collapsed) AFTER_FOLDED_TAGS_INDEX else 0).also { state.list = it }
        }
        val chip = rememberTagChip(editor, translations, counts.countOf, onFavoriteTagLongPress)
        val keyIndex = remember { LazyListKeyIndex() }
        sheetExtras?.scrollToKey?.let { key -> ScrollToKeyEffect(key, listState, keyIndex) }
        val typing = filter.typedInSidewaysPhone()
        FilterOnTopEffect(typing, filter.text, listState, keyIndex)
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = if (typing) 0.dp else 8.dp),
        ) {
            val items = keyIndex.tracking(this)
            items.item(key = "header") { header() }
            if (loading) {
                items.item(key = "loading") { Text("Loading tags...", style = MaterialTheme.typography.bodySmall) }
            } else {
                val fold = TagFold(foldsTags, state.tagsCollapsed) { state.tagsCollapsed = !state.tagsCollapsed }
                items.postTagSections(filter.groups, terms, state.expandedGroups, { label -> state.expandedGroups += label }, fold, filter, sheetExtras, chip)
            }
            items.item(key = "footer") { footer() }
        }
        PostTagQueryTray(
            draft, targetGroup, onSearch,
            onTargetGroup = { index -> state.targetTerm = index?.let { draftGroups[it].terms.first() } },
            confirmation = state.pendingSwitch?.let { pending -> pending.confirmation(post.id.source, editor) { state.pendingSwitch = null } },
            onlyToConfirm = typing,
        )
    }
}

@Composable
private fun rememberTagChip(
    editor: PostTagEditor,
    translations: Map<String, String>,
    countOf: (SearchTerm) -> Int?,
    onFavoriteTagLongPress: ((SourceKey, String) -> Unit)?,
): @Composable (SearchTerm, Boolean) -> Unit {
    val savedTags = LocalPostTagSavedTags.current
    val saved by savedTags.saved.collectAsStateWithLifecycle(initialValue = emptySet())
    val keys = remember(saved) { savedTagKeys(saved) }
    return { term, compact ->
        val isSaved = term.isGeneralTag && isSavedTag(keys, editor.post.id.source, term.value)
        PostTagChip(term, translations[term.value], countOf(term), editor, isSaved, onFavoriteTagLongPress, savedTags.remove, compact)
    }
}

@Composable
private fun ScrollToKeyEffect(key: Any, listState: LazyListState, keyIndex: LazyListKeyIndex) {
    LaunchedEffect(key) {
        val index = snapshotFlow { listState.layoutInfo.totalItemsCount }.mapNotNull { keyIndex.indexOf(key) }.first()
        listState.scrollToItem(index)
    }
}

@Composable
private fun FilterOnTopEffect(enabled: Boolean, text: String, listState: LazyListState, keyIndex: LazyListKeyIndex) {
    LaunchedEffect(enabled, text) {
        if (enabled) snapshotFlow { listState.layoutInfo.viewportSize }.collect { keyIndex.indexOf(TAG_FILTER_KEY)?.let { listState.requestScrollToItem(it) } }
    }
}

@Composable
private fun rememberPostTagCounts(
    post: Post,
    termGroups: List<PostActionTermGroup>,
    tagVideoCountProvider: (SourceKey, String) -> Int?,
    fetchTagVideoCounts: suspend (SourceKey, List<String>) -> Map<String, Int?>,
): PostTagCountView {
    val terms = remember(termGroups) { termGroups.flatMap(PostActionTermGroup::terms) }
    val generalTags = remember(terms) {
        terms.filter(SearchTerm::isGeneralTag).map(SearchTerm::value).distinct()
    }
    val suppliedCounts = remember(post.taxonomy) { postActionSuppliedCounts(post) }
    val generalCounts = remember(suppliedCounts) {
        suppliedCounts.filterKeys(SearchTerm::isGeneralTag).mapKeys { it.key.value }
    }
    val tagVideoCounts = rememberTagCounts(
        post.id.source, generalTags, tagVideoCountProvider, fetchTagVideoCounts, generalCounts, LocalPostTagCounts.current.namesSeries,
    )
    val typedCounts = rememberSearchTermCounts(post.id.source, terms, suppliedCounts)
    val seriesTerms = remember(post.taxonomy, tagVideoCounts.namesSeries) { post.seriesTitleTerms(tagVideoCounts.namesSeries) }
    return PostTagCountView({ term -> if (term.isGeneralTag) tagVideoCounts.counts[term.value] else typedCounts[term] }, seriesTerms)
}

private class PostTagCountView(val countOf: (SearchTerm) -> Int?, val seriesTerms: Set<SearchTerm>)

internal class PendingSourceSwitch(val term: SearchTerm, val excluded: Boolean, val lost: List<SearchTerm>) {
    fun message(source: SourceKey): String {
        val removed = lost.joinToString(", ") { searchTermChipLabel(it, excluded = false) }
        return "${if (excluded) "Excluding" else "Adding"} ${term.value} switches Search to ${source.displayName()} and removes $removed."
    }
}

private fun PendingSourceSwitch.confirmation(source: SourceKey, editor: PostTagEditor, onClose: () -> Unit) = TrayConfirmation(
    message = message(source),
    confirmLabel = "Switch source",
    dismissLabel = "Keep",
    onConfirm = {
        editor.commit(term, excluded)
        onClose()
    },
    onDismiss = onClose,
)

private class PostTagEditor(
    val post: Post,
    val draft: Query?,
    val selection: PostTagSelection,
    val targetGroup: Int?,
    val onAddInclude: (SearchTerm) -> Boolean,
    val onAddExclude: (SearchTerm) -> Boolean,
    val onRemoveInclude: (SearchTerm) -> Unit,
    val onRemoveExclude: (SearchTerm) -> Unit,
    val onAddAlternative: (Int, SearchTerm) -> Boolean,
    val onConfirmSwitch: (PendingSourceSwitch) -> Unit,
    private val extras: PostTagSheetExtras?,
    private val findSeries: ((String) -> Unit)?,
    private val seriesTerms: Set<SearchTerm>,
) {
    val onFork: ((SearchTerm) -> Unit)? get() = extras?.onFork

    fun trailActions(term: SearchTerm): List<TagChipAction> = extras?.trailActions?.invoke(term).orEmpty()

    val levelSelection: PostTagSelection? = extras?.levelQuery?.let { PostTagSelection(post.id.source, it.includeTerms, it.excludeTerms) }

    fun commit(term: SearchTerm, excluded: Boolean): Boolean =
        if (excluded) onAddExclude(term) else onAddInclude(term)

    private fun add(term: SearchTerm, excluded: Boolean, onAccepted: () -> Unit = {}) {
        val lost = draft?.let { SearchDraftReducer.termsLostToPostTerm(it, post.id.source, term) }.orEmpty()
        when {
            lost.isNotEmpty() -> onConfirmSwitch(PendingSourceSwitch(term, excluded, lost))
            commit(term, excluded) -> onAccepted()
        }
    }

    fun tap(term: SearchTerm) {
        when (val effect = tagTapEffect(term, selection, targetGroup)) {
            TagTapEffect.AddRequired -> add(term, excluded = false)
            is TagTapEffect.AddAlternative -> onAddAlternative(effect.groupIndex, term)
            is TagTapEffect.SwitchToExcluded -> add(effect.stored, excluded = true) { onRemoveInclude(effect.stored) }
            is TagTapEffect.Clear -> onRemoveExclude(effect.stored)
        }
    }

    fun canTap(term: SearchTerm): Boolean = targetGroup == null || selection.chipState(term) != TagChipState.NONE ||
        draft?.let { SearchDraftReducer.postTermForGroup(it, post.id.source, targetGroup, term) } != null

    fun hasSeriesActions(term: SearchTerm): Boolean = seriesTitleActions(term, seriesTerms, findSeries).isNotEmpty()

    fun alternateActions(term: SearchTerm): List<TagChipAction> {
        val name = searchTermChipLabel(term, excluded = false)
        val stateActions = when (selection.chipState(term)) {
            TagChipState.NONE -> listOf(TagChipAction("Exclude $name from Search") { add(term, excluded = true) })
            TagChipState.REQUIRED -> listOf(
                TagChipAction("Remove $name from Search") { selection.included(term)?.let(onRemoveInclude) },
            )
            TagChipState.EXCLUDED -> listOf(
                TagChipAction("Include $name in Search") {
                    selection.excluded(term)?.let { stored -> add(stored, excluded = false) { onRemoveExclude(stored) } }
                },
            )
        }
        return stateActions + seriesTitleActions(term, seriesTerms, findSeries)
    }
}

@Composable
private fun PostTagChip(
    term: SearchTerm,
    translation: String?,
    count: Int?,
    editor: PostTagEditor,
    saved: Boolean,
    onFavoriteLongPress: ((SourceKey, String) -> Unit)?,
    onRemoveSaved: (SourceKey, String) -> Unit,
    compact: Boolean,
) {
    val nativeName = searchTermChipLabel(term, excluded = false)
    val name = translation?.let { "$it ($nativeName)" } ?: nativeName
    val state = editor.selection.chipState(term)
    val favorite = onFavoriteLongPress?.takeIf { term.isGeneralTag }
    val haptics = LocalHapticFeedback.current
    val toggleSaved = favorite?.let { save -> savedTagToggle(haptics, saved, save, onRemoveSaved, editor.post.id.source, term.value) }
    val savedLabel = favorite?.let { if (saved) "Remove $name from saved tags" else "Save $name" }
    val shownCount = count?.takeUnless { compact }?.let(::compactTagCount)
    val icon = if (saved) Icons.Default.Star else null
    val fork = editor.onFork?.takeIf { term.isGeneralTag }
    if (fork != null) {
        val moves = editor.trailActions(term) + listOfNotNull(TagChipAction(tagTapLabel(name, state)) { editor.tap(term) }.takeIf { editor.canTap(term) }) +
            editor.alternateActions(term) + listOfNotNull(toggleSaved?.let { TagChipAction(savedLabel.orEmpty(), it) })
        val active = editor.levelSelection?.chipState(term)?.takeIf { it != TagChipState.NONE } ?: state
        TagForkChip(name, postTagChipLabel(term.value, translation), shownCount, compact, active, icon, "saved".takeIf { saved }, moves) { fork(term) }
        return
    }
    val opensMenu = editor.hasSeriesActions(term)
    val saveInMenu = toggleSaved?.takeIf { opensMenu }?.let { TagChipAction(savedLabel.orEmpty(), it) }
    val alternateActions = editor.alternateActions(term) + listOfNotNull(saveInMenu)
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        TagPickerChip(
            label = postTagChipLabel(term.value, translation),
            count = shownCount,
            compact = compact,
            state = state,
            enabled = editor.canTap(term),
            tapLabel = tagTapLabel(name, state),
            onTap = { editor.tap(term) },
            alternateActions = alternateActions,
            onLongPress = if (opensMenu) ({ menuOpen = true }) else toggleSaved,
            longPressLabel = savedLabel.takeUnless { opensMenu },
            leadingIcon = icon,
            stateSuffix = "saved".takeIf { saved },
        )
        if (opensMenu) TagActionMenu(menuOpen, alternateActions) { menuOpen = false }
    }
}

@Composable
fun FavoriteTagActionGrid(
    source: SourceKey,
    entries: List<FavoriteTagEntry>,
    tagVideoCountProvider: (SourceKey, String) -> Int? = LocalPostTagCounts.current.videoCount,
    fetchTagVideoCounts: suspend (SourceKey, List<String>) -> Map<String, Int?> = LocalPostTagCounts.current.fetchVideoCounts,
    emptyText: String = "No saved tags",
    onAddTag: (FavoriteTagEntry) -> Unit,
    onRemoveTag: (FavoriteTagEntry) -> Unit,
    onRenameTag: ((FavoriteTagEntry) -> Unit)? = null,
) {
    val singleTags = remember(entries) { entries.mapNotNull { it.tags.singleOrNull() } }
    val tagVideoCounts = rememberTagCounts(source, singleTags, tagVideoCountProvider, fetchTagVideoCounts).counts

    if (entries.isEmpty()) {
        Text(
            text = emptyText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth.value >= 354f) 3 else 2
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    entries.chunked(columns).forEach { rowTags ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            rowTags.forEach { entry ->
                FavoriteTagActionCell(
                    tag = entry.label,
                    detail = entry.tags.singleOrNull()?.let { tagVideoCounts[it]?.toString() }
                        ?: entry.name?.let { entry.alternativesText }.orEmpty(),
                    onAdd = { onAddTag(entry) },
                    onRemove = { onRemoveTag(entry) },
                    onRename = onRenameTag?.takeIf { entry.tags.size > 1 }?.let { rename -> { rename(entry) } },
                    modifier = Modifier.weight(1f),
                )
            }
            repeat(columns - rowTags.size) {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
        }
    }
}

@Composable
private fun rememberTagCounts(source: SourceKey, tags: List<String>,
    cached: (SourceKey, String) -> Int?, fetch: suspend (SourceKey, List<String>) -> Map<String, Int?>,
    supplied: Map<String, Int> = emptyMap(), namesSeries: (SourceKey, String) -> Boolean? = { _, _ -> false }): TagCounts {
    var counts by remember(source, tags, supplied) { mutableStateOf<Map<String, Int?>>(supplied) }
    var series by remember(source) { mutableStateOf(emptySet<String>()) }
    val currentCached by rememberUpdatedState(cached)
    val currentFetch by rememberUpdatedState(fetch)
    val currentSeries by rememberUpdatedState(namesSeries)
    LaunchedEffect(source, tags, supplied) {
        val readSeries = suspend { withContext(Dispatchers.Default) { tags.filterTo(HashSet()) { currentSeries(source, it) == true } } }
        val known = withContext(Dispatchers.Default) { tags.associateWith { supplied[it] ?: currentCached(source, it) } }
        counts = known
        series = readSeries()
        val missing = tags.filter { known[it] == null || supplied[it] == null && currentSeries(source, it) == null }
        if (missing.isEmpty()) return@LaunchedEffect
        val fetched = withContext(Dispatchers.IO) { currentFetch(source, missing) }
        counts = known + missing.associateWith { fetched[it] ?: known[it] }
        series = readSeries()
    }
    return TagCounts(counts, series)
}

private class TagCounts(val counts: Map<String, Int?>, val namesSeries: Set<String>)

private fun LazyListScope.postTagGroupLabel(label: String) {
    item(key = "group:$label", contentType = "group") {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

private fun LazyListScope.postTagList(
    showLabels: Boolean,
    groups: List<PostActionTermGroup>,
    expandedGroups: Set<String>,
    onExpandGroup: (String) -> Unit,
    filter: TagFilter,
    chip: @Composable (SearchTerm, Boolean) -> Unit,
) {
    if (groups.isEmpty()) {
        item(key = "empty") {
            Text(
                text = if (filter.active) "No tags match \"${filter.text.trim()}\"" else "No search terms",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    groups.forEach { group ->
        if (showLabels) postTagGroupLabel(group.label)
        val collapsed = !filter.active && group.label !in expandedGroups && group.terms.size > COLLAPSE_TAGS_OVER
        postTagRows(group, collapsed, onExpandGroup, chip)
    }
}

private fun LazyListScope.postTagRows(
    group: PostActionTermGroup,
    collapsed: Boolean,
    onExpandGroup: (String) -> Unit,
    chip: @Composable (SearchTerm, Boolean) -> Unit,
) {
    val rows = (if (collapsed) group.terms.take(COLLAPSED_TAG_COUNT) else group.terms).tagChipChunks()
    items(rows.size, key = { "row:${group.label}:$it" }, contentType = { "tags" }) { rowIndex ->
        TagChipRow {
            rows[rowIndex].forEach { term -> chip(term, false) }
            if (collapsed && rowIndex == rows.lastIndex) {
                TextButton(onClick = { onExpandGroup(group.label) }) {
                    Text("+${group.terms.size - COLLAPSED_TAG_COUNT} more")
                }
            }
        }
    }
}

@Composable
private fun PostTagQueryTray(
    draft: Query?,
    targetGroup: Int?,
    onSearch: (() -> Unit)?,
    onTargetGroup: (Int?) -> Unit,
    confirmation: TrayConfirmation?,
    onlyToConfirm: Boolean,
) = QueryTray(
    title = "Your search",
    emptyText = "No tags",
    query = draft,
    targetGroup = targetGroup,
    onTargetGroup = onTargetGroup,
    onSearch = onSearch,
    confirmation = confirmation,
    hidden = onlyToConfirm && confirmation == null,
)

private class TagFold(val enabled: Boolean, val collapsed: Boolean, val onToggle: () -> Unit)

private class TagFilter(
    val groups: List<PostActionTermGroup>,
    val available: Boolean,
    val behindIcon: Boolean,
    val open: Boolean,
    val text: String,
    val focus: Boolean,
    val onText: (String) -> Unit,
    val onOpen: () -> Unit,
    val onClose: () -> Unit,
    val onFocused: () -> Unit,
) {
    val active: Boolean get() = text.isNotBlank()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagFilter.typedInSidewaysPhone(): Boolean = behindIcon && open && windowIsSidewaysPhone() && WindowInsets.isImeVisible

@Composable
private fun rememberTagFilter(
    state: TagFilterState,
    termGroups: List<PostActionTermGroup>,
    translations: Map<String, String>,
    behindIcon: Boolean,
    onOpen: () -> Unit,
): TagFilter {
    val normalized = state.text.normalizedTagFilterText()
    val groups = remember(termGroups, translations, normalized) { filterPostTagGroups(termGroups, normalized, translations) }
    return TagFilter(
        groups = groups,
        available = termGroups.sumOf { it.terms.size } > COLLAPSE_TAGS_OVER,
        behindIcon = behindIcon,
        open = !behindIcon || state.open,
        text = state.text,
        focus = state.focus,
        onText = {
            state.text = it
            state.open = true
        },
        onOpen = {
            state.open = true
            state.focus = true
            onOpen()
        },
        onClose = {
            state.open = false
            state.focus = false
        },
        onFocused = { state.focus = false },
    )
}

internal fun filterPostTagGroups(
    groups: List<PostActionTermGroup>,
    normalizedFilter: String,
    translations: Map<String, String>,
): List<PostActionTermGroup> {
    if (normalizedFilter.isEmpty()) return groups
    fun matches(term: SearchTerm) = normalizedFilter in term.value.normalizedTagFilterText() ||
        translations[term.value]?.normalizedTagFilterText()?.contains(normalizedFilter) == true
    return groups.mapNotNull { group -> group.terms.filter(::matches).takeIf { it.isNotEmpty() }?.let { group.copy(terms = it) } }
}

@Composable
private fun PostTagFilterField(filter: TagFilter) {
    val focusRequester = remember { FocusRequester() }
    TagFilterField(
        value = filter.text,
        onValueChange = filter.onText,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).focusRequester(focusRequester),
        onClose = if (filter.behindIcon) filter.onClose else null,
    )
    if (filter.focus) {
        LaunchedEffect(Unit) {
            focusRequester.requestFocus()
            filter.onFocused()
        }
    }
}

private fun LazyListScope.postTagSections(
    groups: List<PostActionTermGroup>,
    terms: List<SearchTerm>,
    expandedGroups: Set<String>,
    onExpandGroup: (String) -> Unit,
    fold: TagFold,
    filter: TagFilter,
    sheetExtras: PostTagSheetExtras?,
    chip: @Composable (SearchTerm, Boolean) -> Unit,
) {
    if (fold.enabled) {
        item(key = "tags-header") {
            FoldHeader(
                "Tags", "tags", terms.size.toString(), fold.collapsed, fold.onToggle,
                trailing = if (filter.available && filter.behindIcon && !filter.open) {
                    { IconButton(onClick = filter.onOpen) { Icon(Icons.Default.Search, contentDescription = "Filter tags") } }
                } else {
                    null
                },
            )
        }
    }
    if (fold.enabled && fold.collapsed) {
        item(key = "tags-peek") { TagPeekRow(terms.take(PEEK_TAG_COUNT), chip) }
    } else {
        if (filter.available && filter.open) item(key = TAG_FILTER_KEY) { PostTagFilterField(filter) }
        val showLabels = !fold.enabled || groups.singleOrNull()?.label != "Tags"
        postTagList(showLabels, groups, expandedGroups, onExpandGroup, filter, chip)
    }
    sheetExtras?.afterTags?.invoke(this)
}

@Composable
private fun TagPeekRow(terms: List<SearchTerm>, chip: @Composable (SearchTerm, Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .fadeOutAtEnd()
            .horizontalScroll(rememberScrollState(), enabled = false),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        terms.forEach { term -> chip(term, true) }
    }
}

@Composable
private fun FavoriteTagActionCell(
    tag: String,
    detail: String,
    onAdd: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    onRename: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TagSelectionSurface(
            tag = tag,
            active = false,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = detail,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.58f),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TagActionPill(
                actionLabel = "Include $tag in Search",
                icon = { Text("+", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = onAdd,
                modifier = Modifier.weight(1f),
            )
            onRename?.let { rename ->
                TagActionPill(
                    actionLabel = "Name $tag",
                    icon = { Icon(imageVector = Icons.Default.Edit, contentDescription = null) },
                    onClick = rename,
                    modifier = Modifier.weight(1f),
                )
            }
            TagActionPill(
                actionLabel = "Remove $tag from saved tags",
                icon = { Icon(imageVector = Icons.Default.Delete, contentDescription = null) },
                onClick = onRemove,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun TagSelectionSurface(
    tag: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    longPressModifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        modifier = modifier.then(longPressModifier),
        shape = RoundedCornerShape(999.dp),
        color = if (active) {
            accent.copy(alpha = 0.16f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
        },
    ) {
        Text(
            text = tag,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun TagActionPill(
    actionLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { contentDescription = actionLabel }
            .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
    ) {
        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), Alignment.Center) { icon() }
    }
}

private const val TAG_FILTER_KEY = "tag-filter"
private const val AFTER_FOLDED_TAGS_INDEX = 3
private const val PEEK_TAG_COUNT = 10
private const val COLLAPSE_TAGS_OVER = 16
private const val COLLAPSED_TAG_COUNT = 12
