package com.theoriacodex.app.series

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.inReadingOrder

data class SeriesSeasons(
    val titles: List<String> = emptyList(),
    val selected: String? = null,
    val addresses: Set<String>? = null,
) {
    fun holds(entry: StoredSeriesEntry): Boolean = addresses == null || entry.entry.address in addresses

    fun holds(address: String): Boolean = addresses == null || address in addresses
}

internal fun seriesSeasons(entries: List<StoredSeriesEntry>, continueWith: StoredSeriesEntry?, chosen: String?): SeriesSeasons {
    val titles = entries.filter { it.sourceOrder >= 0 }.inReadingOrder().asReversed().mapNotNull { it.entry.season }.distinct()
    if (titles.isEmpty()) return SeriesSeasons()
    val selected = chosen?.takeIf { it in titles } ?: continueWith?.entry?.season?.takeIf { it in titles } ?: titles.last()
    return SeriesSeasons(titles, selected, entries.filter { it.entry.season == selected }.mapTo(HashSet()) { it.entry.address })
}

@Composable
internal fun SeasonHeaderLabel(label: String, seasons: SeriesSeasons, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    val selected = seasons.selected?.takeIf { seasons.titles.size > 1 }
    if (selected == null) {
        Text(label, modifier, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        return
    }
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.clickable(role = Role.DropdownList) { open = true }, verticalAlignment = Alignment.CenterVertically) {
            Text(
                "$selected · $label",
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            seasons.titles.forEach { title ->
                DropdownMenuItem(text = { Text(title) }, onClick = {
                    open = false
                    onSelect(title)
                })
            }
        }
    }
}
