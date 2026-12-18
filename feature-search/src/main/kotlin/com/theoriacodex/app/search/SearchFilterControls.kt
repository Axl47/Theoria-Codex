package com.theoriacodex.app.search

import com.theoriacodex.app.ui.components.TheoriaDatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDateRangePickerState
import com.theoriacodex.app.ui.components.FilterChoiceChip
import com.theoriacodex.app.ui.components.FilterSection
import com.theoriacodex.domain.model.DateRange
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.tags.FavoriteTagActionGrid
import com.theoriacodex.data.repository.FavoriteTagEntry
import com.theoriacodex.domain.model.SourceKey

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoriteTagSheet(
    sections: List<FavoriteTagSection>,
    emptyMessage: String,
    onAddTag: (FavoriteTagEntry) -> Unit,
    onRemoveTag: (SourceKey, List<String>) -> Unit,
    onRenameTag: (FavoriteTagEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    ExpandedBottomSheet(onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Saved tags", style = MaterialTheme.typography.titleLarge)
            Text(
                "Saved tags add to the search you're building. Save a tag by holding it in a post's info, " +
                    "or an “or” group from the composer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (sections.isEmpty()) {
                Text(emptyMessage, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                sections.forEachIndexed { index, section ->
                    FavoriteTagSectionContent(
                        section, onAddTag, onRemoveTag, onRenameTag,
                    )
                    if (index != sections.lastIndex) HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun FavoriteTagSectionContent(
    section: FavoriteTagSection,
    onAddTag: (FavoriteTagEntry) -> Unit,
    onRemoveTag: (SourceKey, List<String>) -> Unit,
    onRenameTag: (FavoriteTagEntry) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(section.source.displayName(), style = MaterialTheme.typography.titleSmall)
        FavoriteTagActionGrid(
            source = section.source,
            entries = section.entries,
            onAddTag = onAddTag,
            onRemoveTag = { entry -> onRemoveTag(section.source, entry.tags) },
            onRenameTag = onRenameTag,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateRangeFilterSection(range: DateRange?, onRangeChange: (DateRange?) -> Unit) {
    val now = remember { System.currentTimeMillis() }
    val preset = presetFor(range)
    val custom = range as? DateRange.Between
    var picking by remember { mutableStateOf(false) }
    FilterSection("Date") {
        DateRangePreset.entries.forEach { option ->
            FilterChoiceChip(option.label, preset == option) { onRangeChange(option.range) }
        }
        val customLabel = range?.takeIf { preset == null }?.let(::dateRangeLabel) ?: "Custom"
        FilterChoiceChip(customLabel, preset == null) { picking = true }
    }
    if (!picking) return
    val pickerState = rememberDateRangePickerState(
        initialSelectedStartDateMillis = custom?.fromEpochMs,
        initialSelectedEndDateMillis = custom?.toEpochMs,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= now
        },
    )
    TheoriaDatePickerDialog(
        onDismissRequest = { picking = false },
        dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        confirmButton = {
            TextButton(
                enabled = pickerState.selectedEndDateMillis != null,
                onClick = {
                    val from = pickerState.selectedStartDateMillis
                    val to = pickerState.selectedEndDateMillis
                    if (from != null && to != null) onRangeChange(customDateRange(from, to))
                    picking = false
                },
            ) { Text("Apply") }
        },
    ) {
        DateRangePicker(state = pickerState, modifier = Modifier.weight(1f))
    }
}
