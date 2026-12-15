package com.theoriacodex.app.search

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.recents.SavedSearchName
import com.theoriacodex.app.recents.SavedSearchNameDialog
import com.theoriacodex.app.search.state.SearchAction
import com.theoriacodex.app.tags.TagPickerChip
import com.theoriacodex.app.tags.tagTapLabel
import com.theoriacodex.app.ui.components.NameEntryDialog
import com.theoriacodex.data.repository.FavoriteTagEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.model.Query

private val SAVED_CHIP_MAX_WIDTH = 240.dp

@Composable
internal fun ComposerSavedSection(
    savedSearches: ComposerSavedSearches,
    savedTags: ComposerSavedTags,
    draft: Query,
    targetIndex: Int,
    onManageSavedTags: () -> Unit,
    onAction: (SearchAction) -> Unit,
) {
    val showSearches = savedSearches.entries.isNotEmpty() || savedSearches.action != null
    if (showSearches) SavedSearchesPart(savedSearches)
    if (savedTags.entries.isEmpty()) return
    if (showSearches) HorizontalDivider(Modifier.padding(top = 8.dp))
    SavedPartHeader("Saved tags") {
        if (savedTags.entries.isNotEmpty()) {
            TextButton(
                onClick = onManageSavedTags,
                modifier = Modifier.semantics { contentDescription = "Manage saved tags" },
            ) { Text("Manage") }
        }
    }
    SavedTagChips(savedTags, draft, targetIndex, onAction)
}

@Composable
private fun SavedSearchesPart(savedSearches: ComposerSavedSearches) {
    val action = savedSearches.action
    var naming by remember { mutableStateOf(false) }
    SavedPartHeader("Saved searches") {
        if (action is ComposerSavedSearchAction.Save) {
            TextButton(onClick = { naming = true }) {
                Icon(Icons.Default.BookmarkAdd, null, Modifier.size(18.dp))
                Text("Save", Modifier.padding(start = 4.dp))
            }
        }
        if (savedSearches.entries.isNotEmpty()) {
            TextButton(
                onClick = savedSearches.onManage,
                modifier = Modifier.semantics { contentDescription = "Manage saved searches" },
            ) { Text("Manage") }
        }
    }
    if (action is ComposerSavedSearchAction.Update) SavedSearchUpdateRow(action)
    if (savedSearches.entries.isNotEmpty()) SavedSearchChips(savedSearches)
    if (naming && action is ComposerSavedSearchAction.Save) {
        SavedSearchNameDialog(
            initialName = action.suggestedName,
            renaming = false,
            onDismiss = { naming = false },
            onConfirm = { name ->
                action.onSave(name)
                naming = false
            },
        )
    }
}

@Composable
private fun SavedSearchUpdateRow(update: ComposerSavedSearchAction.Update) {
    FilledTonalButton(
        onClick = { update.onUpdate?.invoke() },
        enabled = update.onUpdate != null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Update “${update.name}”", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    update.conflict?.let { name ->
        Text(
            "“$name” already saves this search.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun SavedPartHeader(title: String, actions: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { ComposerSectionTitle(title) }
        actions()
    }
}

@Composable
private fun SavedSearchChips(savedSearches: ComposerSavedSearches) {
    val play = savedSearches.onPlay
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(savedSearches.entries, key = SavedSearchEntry::id) { entry ->
            val menu = remember { mutableStateOf(false) }
            Box {
                FilterChip(
                    selected = savedSearches.isCurrent(entry),
                    onClick = { savedSearches.onOpen(entry) },
                    label = { SavedSearchName(entry, Modifier.widthIn(max = SAVED_CHIP_MAX_WIDTH)) },
                    leadingIcon = { Icon(Icons.Default.Bookmark, null, Modifier.size(16.dp)) },
                    modifier = if (play != null) Modifier.longPressOpens(menu, "Play") else Modifier,
                )
                if (play != null) {
                    DropdownMenu(expanded = menu.value, onDismissRequest = { menu.value = false }) {
                        DropdownMenuItem(text = { Text("Play") }, onClick = { menu.value = false; play(entry) })
                    }
                }
            }
        }
    }
}

private fun Modifier.longPressOpens(menu: MutableState<Boolean>, label: String): Modifier =
    semantics { onLongClick(label) { menu.value = true; true } }
        .pointerInput(menu) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val endedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    waitForUpOrCancellation(PointerEventPass.Initial)
                    true
                }
                if (endedEarly != null) return@awaitEachGesture
                menu.value = true
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }

@Composable
private fun SavedTagChips(savedTags: ComposerSavedTags, draft: Query, targetIndex: Int, onAction: (SearchAction) -> Unit) {
    var menuFor by remember { mutableStateOf<FavoriteTagEntry?>(null) }
    var renaming by remember { mutableStateOf<FavoriteTagEntry?>(null) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(savedTags.entries, key = FavoriteTagEntry::key) { tag ->
            val chipState = tag.state(draft)
            val group = tag.tags.size > 1
            Box {
                TagPickerChip(
                    label = tag.label,
                    count = null,
                    state = chipState,
                    enabled = tag.canTap(draft, targetIndex),
                    tapLabel = if (group) savedGroupTapLabel(tag.label, chipState) else tagTapLabel(tag.label, chipState),
                    onTap = { tag.tapActions(draft, targetIndex).forEach(onAction) },
                    leadingIcon = Icons.Default.Star,
                    reserveCountSlot = false,
                    modifier = Modifier.widthIn(max = SAVED_CHIP_MAX_WIDTH),
                    onLongPress = { menuFor = tag },
                    longPressLabel = "Edit ${tag.label}",
                )
                SavedTagMenu(
                    expanded = menuFor == tag,
                    canRename = group,
                    onDismiss = { menuFor = null },
                    onRename = { menuFor = null; renaming = tag },
                    onRemove = { menuFor = null; savedTags.onRemove(tag.source, tag.tags) },
                )
            }
        }
    }
    renaming?.let { entry ->
        OrGroupNameDialog(entry, onDismiss = { renaming = null }) { name ->
            savedTags.onRename(entry.source, entry.tags, name)
            renaming = null
        }
    }
}

@Composable
internal fun OrGroupNameDialog(entry: FavoriteTagEntry, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    NameEntryDialog(
        title = "Name “or” group",
        initialName = entry.name.orEmpty(),
        optional = true,
        hint = "Leave blank to show it as ${entry.alternativesText}.",
        onDismiss = onDismiss,
        onSave = onSave,
    )
}

@Composable
private fun SavedTagMenu(expanded: Boolean, canRename: Boolean, onDismiss: () -> Unit, onRename: () -> Unit, onRemove: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (canRename) {
            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = onRename)
        }
        DropdownMenuItem(
            text = { Text("Remove from saved tags") },
            leadingIcon = { Icon(Icons.Default.Delete, null) },
            onClick = onRemove,
        )
    }
}
