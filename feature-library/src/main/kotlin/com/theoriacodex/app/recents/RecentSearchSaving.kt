package com.theoriacodex.app.recents

import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import com.theoriacodex.app.ui.components.ActionMenuRow
import com.theoriacodex.app.ui.components.ActionMenuSheet
import com.theoriacodex.app.ui.components.InlineNameField
import com.theoriacodex.data.repository.MAX_SAVED_SEARCH_NAME_LENGTH
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.SearchReplay
import com.theoriacodex.data.repository.replayIdentity

class RecentSearchSaves(
    val saved: List<SavedSearchEntry>,
    val justSavedId: String?,
    val save: (name: String, RecentSearchEntry) -> Unit,
    val rename: (id: String, name: String) -> Unit,
)

internal class RecentSearchSaving(
    private val saves: RecentSearchSaves,
    private val savedByReplay: Map<SearchReplay, SavedSearchEntry>,
    val renamingHash: String?,
    val startRename: (RecentSearchEntry) -> Unit,
    private val endRename: () -> Unit,
) {
    val justSavedId: String? get() = saves.justSavedId

    fun savedFor(entry: RecentSearchEntry): SavedSearchEntry? = savedByReplay[entry.replayIdentity()]

    fun bookmark(entry: RecentSearchEntry) {
        if (savedFor(entry) == null) saves.save(savedSearchName(entry), entry) else startRename(entry)
    }

    fun finishRename(saved: SavedSearchEntry, name: String?) {
        endRename()
        name?.let { saves.rename(saved.id, it) }
    }
}

@Composable
internal fun rememberRecentSearchSaving(saves: RecentSearchSaves?): RecentSearchSaving? {
    var renamingHash by rememberSaveable { mutableStateOf<String?>(null) }
    val saved = saves?.saved.orEmpty()
    val savedByReplay = remember(saved) { saved.asReversed().associateBy { it.search.replayIdentity() } }
    return saves?.let { RecentSearchSaving(it, savedByReplay, renamingHash, { entry -> renamingHash = entry.queryHash }, { renamingHash = null }) }
}

internal fun RecentSearchSaving?.renaming(entry: RecentSearchEntry): SavedSearchEntry? =
    this?.takeIf { it.renamingHash == entry.queryHash }?.savedFor(entry)

@Composable
internal fun SavedSearchNameField(saved: SavedSearchEntry, saving: RecentSearchSaving, style: TextStyle, modifier: Modifier) {
    InlineNameField(saved.name, style, modifier) { name -> saving.finishRename(saved, name) }
}

@Composable
internal fun SaveSearchControl(entry: RecentSearchEntry, saving: RecentSearchSaving) {
    val colors = MaterialTheme.colorScheme
    val saved = saving.savedFor(entry)
    when {
        saved == null -> IconButton(onClick = { saving.bookmark(entry) }) {
            Icon(Icons.Default.BookmarkBorder, "Save search", tint = colors.primary)
        }
        saved.id == saving.justSavedId -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Saved", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            TextButton(onClick = { saving.startRename(entry) }) { Text("Rename") }
        }
        else -> IconButton(onClick = { saving.startRename(entry) }) {
            Icon(Icons.Default.Bookmark, "Rename ${saved.name}", tint = colors.primary)
        }
    }
}

@Composable
internal fun RecentSearchMenu(
    entry: RecentSearchEntry,
    saving: RecentSearchSaving?,
    onRemove: ((RecentSearchEntry) -> Unit)?,
    onDismiss: () -> Unit,
) {
    ActionMenuSheet(onDismiss) {
        saving?.let { save ->
            val saved = save.savedFor(entry) != null
            ActionMenuRow(
                if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                if (saved) "Rename saved search" else "Save search",
            ) {
                onDismiss()
                save.bookmark(entry)
            }
        }
        onRemove?.let { remove ->
            ActionMenuRow(Icons.Default.Delete, REMOVE_FROM_HISTORY, tint = MaterialTheme.colorScheme.error) {
                onDismiss()
                remove(entry)
            }
        }
    }
}

private fun savedSearchName(entry: RecentSearchEntry) = recentSearchPresentation(entry).title.take(MAX_SAVED_SEARCH_NAME_LENGTH)
