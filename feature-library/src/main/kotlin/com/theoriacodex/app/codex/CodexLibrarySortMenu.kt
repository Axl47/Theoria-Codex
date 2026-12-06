package com.theoriacodex.app.codex

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.theoriacodex.app.ui.components.label
import com.theoriacodex.app.ui.components.SortMenu
import com.theoriacodex.app.ui.components.labelOf
import com.theoriacodex.data.repository.CodexLibrarySort
import com.theoriacodex.domain.model.next

@Composable
internal fun CodexLibrarySortMenu(sort: CodexLibrarySort, onChange: (CodexLibrarySort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val label = CodexLibrarySortOptions.labelOf(sort.choice.key)
        val direction = sort.choice.direction
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics {
                contentDescription = "$SORT_CODICES: $label"
                direction?.let { stateDescription = it.label }
                onClick(label = SORT_CODICES) { expanded = true; true }
            },
        ) { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null) }
        SortMenu(
            expanded = expanded,
            onDismiss = { expanded = false },
            options = CodexLibrarySortOptions,
            choice = sort.choice,
            onPick = { key -> onChange(CodexLibrarySort.entries.next(sort, key)) },
        )
    }
}

internal const val SORT_CODICES = "Sort Codices"
