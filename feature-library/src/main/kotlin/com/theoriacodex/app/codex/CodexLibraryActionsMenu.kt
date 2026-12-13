package com.theoriacodex.app.codex

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.media.TRANSFERS_LABEL
import com.theoriacodex.app.ui.components.SortDirectionMark
import com.theoriacodex.app.ui.components.SortMenu
import com.theoriacodex.app.ui.components.label
import com.theoriacodex.app.ui.components.labelOf
import com.theoriacodex.data.repository.CodexLibrarySort
import com.theoriacodex.domain.model.next

@Composable
internal fun CodexLibraryActionsMenu(
    sort: CodexLibrarySort,
    onSortChange: (CodexLibrarySort) -> Unit,
    onNewCodex: () -> Unit,
    onOpenTransfers: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, contentDescription = LIBRARY_ACTIONS) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            LibraryAction(Icons.Default.Add, NEW_CODEX) {
                expanded = false
                onNewCodex()
            }
            val direction = sort.choice.direction
            DropdownMenuItem(
                text = { Text(SORT_CODICES) },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null) },
                trailingIcon = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(CodexLibrarySortOptions.labelOf(sort.choice.key))
                        direction?.let { SortDirectionMark(it) }
                    }
                },
                modifier = Modifier.semantics { direction?.let { stateDescription = it.label } },
                onClick = {
                    expanded = false
                    sorting = true
                },
            )
            onOpenTransfers?.let { open ->
                LibraryAction(Icons.Default.Download, TRANSFERS_LABEL) {
                    expanded = false
                    open()
                }
            }
        }
        SortMenu(
            expanded = sorting,
            onDismiss = { sorting = false },
            options = CodexLibrarySortOptions,
            choice = sort.choice,
            onPick = { key -> onSortChange(CodexLibrarySort.entries.next(sort, key)) },
        )
    }
}

@Composable
private fun LibraryAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, leadingIcon = { Icon(icon, contentDescription = null) }, onClick = onClick)
}

internal const val LIBRARY_ACTIONS = "Library actions"
internal const val NEW_CODEX = "New Codex"
internal const val SORT_CODICES = "Sort Codices"
