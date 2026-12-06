package com.theoriacodex.app.series

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.components.NameEntryDialog
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.app.ui.undo.UndoAnchor
import com.theoriacodex.app.ui.undo.UndoOffer
import com.theoriacodex.data.repository.MAX_SHELF_NAME_LENGTH
import com.theoriacodex.data.repository.SeriesShelf

internal class ShelfTools(
    val onChoose: (Long?) -> Unit,
    val onRename: (Long, String, (Boolean) -> Unit) -> Unit,
    val onDelete: (Long) -> Unit,
)

@Composable
internal fun rememberShelfTools(viewModel: SeriesTabViewModel): ShelfTools {
    val undo = LocalUndoSlot.current
    return remember(viewModel, undo) {
        ShelfTools(
            onChoose = viewModel::chooseShelf,
            onRename = viewModel::renameShelf,
            onDelete = { id ->
                viewModel.removeShelf(id) { removed ->
                    undo.offer(undo.scope, UndoOffer(SHELF_DELETED, UndoAnchor.App) { viewModel.shelves.restore(removed) })
                }
            },
        )
    }
}

@Composable
internal fun ShelfChips(content: SeriesTabContent, tools: ShelfTools, modifier: Modifier = Modifier) {
    var renaming by remember { mutableStateOf<SeriesShelf?>(null) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        content.shelves.forEach { shelf ->
            val selected = content.shelf == shelf.id
            ShelfChip(
                shelf,
                selected,
                onClick = { tools.onChoose(shelf.id.takeUnless { selected }) },
                onRename = { renaming = shelf },
                onDelete = { tools.onDelete(shelf.id) },
            )
        }
    }
    renaming?.let { shelf -> RenameShelfDialog(shelf, tools.onRename) { renaming = null } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfChip(shelf: SeriesShelf, selected: Boolean, onClick: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Box {
        Surface(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .height(FilterChipDefaults.Height)
                .semantics { this.selected = selected }
                .combinedClickable(role = Role.Button, onLongClickLabel = SHELF_OPTIONS, onLongClick = { menu = true }, onClick = onClick),
            shape = FilterChipDefaults.shape,
            color = if (selected) scheme.secondaryContainer else Color.Transparent,
            contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
            border = FilterChipDefaults.filterChipBorder(enabled = true, selected = selected),
        ) {
            Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text(shelf.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; onRename() })
            DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
        }
    }
}

@Composable
private fun RenameShelfDialog(shelf: SeriesShelf, onRename: (Long, String, (Boolean) -> Unit) -> Unit, onDismiss: () -> Unit) {
    var taken by remember { mutableStateOf(false) }
    NameEntryDialog(
        title = "Rename shelf",
        initialName = shelf.name,
        onDismiss = onDismiss,
        onSave = { name -> onRename(shelf.id, name) { renamed -> if (renamed) onDismiss() else taken = true } },
        maxLength = MAX_SHELF_NAME_LENGTH,
        error = NAME_IN_USE.takeIf { taken },
        onEdit = { taken = false },
    )
}

internal const val SHELF_DELETED = "Shelf deleted"
private const val SHELF_OPTIONS = "Shelf options"
