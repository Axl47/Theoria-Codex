package com.theoriacodex.app.recommend

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.components.DropdownChip
import com.theoriacodex.app.ui.components.SourceSheet
import com.theoriacodex.app.ui.components.SourceSheetSelection
import com.theoriacodex.domain.model.SourceKey

@Composable
internal fun ForYouSourceChip(
    sources: List<SourceKey>,
    selected: Set<SourceKey>,
    onSelect: (Set<SourceKey>) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val label = when (selected.size) {
        0 -> "Unified"
        1 -> selected.single().displayName()
        else -> "${selected.size} sources"
    }
    Box {
        DropdownChip(
            onClick = { expanded = true },
            onClickLabel = "Choose sources",
            modifier = Modifier.semantics { contentDescription = "For You source: $label" },
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (expanded) {
            SourceSheet(
                selection = SourceSheetSelection(sources, selected, sources.toSet()),
                onPick = { onSelect(setOfNotNull(it)) },
                onApply = onSelect,
                onDismiss = { expanded = false },
            )
        }
    }
}

@Composable
internal fun SharedWidthRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val gap = 8.dp.roundToPx()
        val room = constraints.maxWidth - gap * (measurables.size - 1).coerceAtLeast(0)
        val widths = sharedWidths(measurables.map { it.maxIntrinsicWidth(constraints.maxHeight) }, room.coerceAtLeast(0))
        val placed = measurables.mapIndexed { index, measurable ->
            measurable.measure(Constraints(maxWidth = widths[index], maxHeight = constraints.maxHeight))
        }
        val height = placed.maxOfOrNull { it.height } ?: 0
        layout(constraints.maxWidth, height) {
            var x = 0
            placed.forEach {
                it.placeRelative(x, (height - it.height) / 2)
                x += it.width + gap
            }
        }
    }
}

internal fun sharedWidths(wanted: List<Int>, room: Int): List<Int> {
    var left = room
    val given = IntArray(wanted.size)
    wanted.indices.sortedBy(wanted::get).forEachIndexed { rank, index ->
        given[index] = minOf(wanted[index], left / (wanted.size - rank))
        left -= given[index]
    }
    return given.toList()
}
