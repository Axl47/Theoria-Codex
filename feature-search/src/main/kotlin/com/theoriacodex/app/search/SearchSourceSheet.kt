package com.theoriacodex.app.search

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.source.LocalSourceHealth
import com.theoriacodex.app.source.SourceHealth
import com.theoriacodex.app.source.SourceIcon
import com.theoriacodex.app.source.SourceLetterIcon
import com.theoriacodex.app.source.SourcePresentationGroup
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.LocalNetworkOnline
import com.theoriacodex.app.ui.components.ActionMenuDivider
import com.theoriacodex.app.ui.components.ActionMenuRow
import com.theoriacodex.app.ui.components.COMBINED_SOURCES_MARK
import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import com.theoriacodex.app.ui.components.folderIcon
import com.theoriacodex.app.ui.components.shortLabel
import com.theoriacodex.app.ui.components.sourceFolders
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunStatus

internal class SearchSourceRecovery(
    val retryEnabled: Boolean = false,
    val onRetrySource: (SourceKey) -> Unit = {},
    val onOpenAccounts: (() -> Unit)? = null,
)

internal class SearchSourceSelection(
    val scope: SearchSourceScope,
    val sources: List<SourceKey>,
    unifiedSources: Set<SourceKey>,
) {
    val included: Set<SourceKey> =
        if (scope == SearchSourceScope.GlobalUnified) unifiedSources else scope.explicitSources.toSet()
}

private class SourceListState {
    var checked by mutableStateOf<Set<SourceKey>?>(null)
    var folder by mutableStateOf<SourcePresentationGroup?>(null)
}

@Composable
internal fun SearchSourceSheet(
    selection: SearchSourceSelection,
    failures: List<SourceRunStatus>,
    recovery: SearchSourceRecovery,
    onModeSelected: (QueryMode) -> Unit,
    onSourcesSelected: (Set<SourceKey>) -> Unit,
    onTemporarySourceToggled: (SourceKey) -> Unit,
    onOpenSourceMix: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val list = remember { SourceListState() }
    val health = LocalSourceHealth.current
    val select: (SourceKey?) -> Unit = { source ->
        onDismiss()
        selection.pick(source, health, onModeSelected)
    }
    ExpandedBottomSheet(onDismiss) {
        SourceSheetHeader(canSelectSeveral = list.checked == null) {
            list.checked = selection.included.intersect(selection.sources.toSet())
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val browsingRoot = list.checked == null && list.folder == null
            if (browsingRoot) FailedSources(failures, recovery, onDismiss, select)
            SourceList(selection, list, select, onTemporarySourceToggled, if (browsingRoot) failures else emptyList())
            if (browsingRoot && onOpenSourceMix != null) {
                ActionMenuDivider()
                ActionMenuRow(Icons.Default.Tune, SettingDestinations.SourceMix.title) {
                    onDismiss()
                    onOpenSourceMix()
                }
            }
        }
        list.checked?.let { checked ->
            SelectionActions(checked.size, onCancel = { list.checked = null }) {
                onDismiss()
                selection.applyChecked(checked, health, onSourcesSelected)
            }
        }
    }
}

private fun SearchSourceSelection.pick(source: SourceKey?, health: SourceHealth, onModeSelected: (QueryMode) -> Unit) {
    if (source == null) {
        if (scope != SearchSourceScope.GlobalUnified) onModeSelected(QueryMode.Unified)
    } else if (acceptsSource(source, health)) {
        onModeSelected(QueryMode.Source(source))
    }
}

private fun SearchSourceSelection.acceptsSource(source: SourceKey, health: SourceHealth): Boolean =
    scope != SearchSourceScope.Single(source) && !health.onPick(source)

private fun SearchSourceSelection.applyChecked(
    checked: Set<SourceKey>,
    health: SourceHealth,
    onSourcesSelected: (Set<SourceKey>) -> Unit,
) {
    val single = checked.singleOrNull()
    val changed = if (single == null) checked.isNotEmpty() && checked != included else acceptsSource(single, health)
    if (changed) onSourcesSelected(checked)
}

@Composable
private fun SourceSheetHeader(canSelectSeveral: Boolean, onSelectSeveral: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 28.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Sources", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (canSelectSeveral) TextButton(onClick = onSelectSeveral) { Text("Select several") }
    }
}

@Composable
private fun SelectionActions(count: Int, onCancel: () -> Unit, onApply: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        TextButton(onClick = onCancel) { Text("Cancel") }
        Button(enabled = count > 0, onClick = onApply) {
            Text(if (count == 1) "Use 1 source" else "Use $count sources")
        }
    }
}

@Composable
private fun SourceList(
    selection: SearchSourceSelection,
    list: SourceListState,
    onSelect: (SourceKey?) -> Unit,
    onTemporarySourceToggled: (SourceKey) -> Unit,
    failed: List<SourceRunStatus>,
) {
    val folders = sourceFolders(selection.sources)
    val folder = list.folder?.takeIf(folders::containsKey)
    if (folder != null) {
        ActionMenuRow(Icons.AutoMirrored.Filled.ArrowBack, "Back to sources") { list.folder = null }
        folders.getValue(folder).forEach { SourceChoice(it, selection, list, onSelect, onTemporarySourceToggled) }
        return
    }
    if (list.checked == null) {
        SourceSheetRow(
            label = "Unified",
            selected = selection.scope == SearchSourceScope.GlobalUnified,
            icon = { SourceLetterIcon(COMBINED_SOURCES_MARK) },
            modifier = Modifier.clickable(role = Role.Button) { onSelect(null) },
        )
    }
    val folded = folders.values.flatten().toSet()
    selection.sources.filterNot { key -> key in folded || failed.any { it.source == key } }.forEach {
        SourceChoice(it, selection, list, onSelect, onTemporarySourceToggled)
    }
    folders.forEach { (group, members) ->
        SourceFolder(group, members, list.checked ?: selection.included) { list.folder = group }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SourceChoice(
    source: SourceKey,
    selection: SearchSourceSelection,
    list: SourceListState,
    onSelect: (SourceKey?) -> Unit,
    onTemporarySourceToggled: (SourceKey) -> Unit,
) {
    val name = source.displayName()
    val checked = list.checked
    val selected = source in (checked ?: selection.included)
    val interaction = if (checked != null) {
        Modifier.toggleable(value = selected, role = Role.Checkbox) { include ->
            list.checked = if (include) checked + source else checked - source
        }
    } else {
        Modifier.combinedClickable(
            role = Role.Button,
            onClickLabel = "Select $name",
            onLongClickLabel = "Add or remove $name from Unified search",
            onClick = { onSelect(source) },
            onLongClick = { onTemporarySourceToggled(source) },
        )
    }
    val issue = LocalSourceHealth.current.issues[source]?.shortLabel()
    SourceSheetRow(
        label = name,
        selected = selected,
        icon = { SourceIcon(source) },
        modifier = interaction,
        issue = issue,
        trailing = {
            if (checked != null) Checkbox(checked = selected, onCheckedChange = null)
            else if (selected && selection.scope != SearchSourceScope.GlobalUnified) SourceCheck()
        },
    )
}

@Composable
private fun SourceFolder(
    group: SourcePresentationGroup,
    members: List<SourceKey>,
    included: Set<SourceKey>,
    onOpen: () -> Unit,
) {
    val label = requireNotNull(group.folderLabel)
    val icon = group.folderIcon
    SourceSheetRow(
        label = label,
        selected = members.any(included::contains),
        icon = { if (icon != null) Icon(icon, contentDescription = null) else SourceLetterIcon(label) },
        modifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
        trailing = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null) },
    )
}

@Composable
private fun SourceSheetRow(
    label: String,
    selected: Boolean,
    icon: @Composable () -> Unit,
    modifier: Modifier,
    issue: String? = null,
    trailing: @Composable () -> Unit = { if (selected) SourceCheck() },
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .then(modifier)
            .semantics {
                this.selected = selected
                contentDescription = issue?.let { "$label, $it" } ?: label
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) { icon() }
        Text(label, Modifier.weight(1f).clearAndSetSemantics {}, style = MaterialTheme.typography.bodyLarge)
        issue?.let {
            Text(
                it,
                Modifier.clearAndSetSemantics {},
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        trailing()
    }
}

@Composable
private fun SourceCheck() {
    Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
}

@Composable
private fun FailedSources(
    failures: List<SourceRunStatus>,
    recovery: SearchSourceRecovery,
    onDismiss: () -> Unit,
    onSelect: (SourceKey) -> Unit,
) {
    if (failures.isEmpty()) return
    val online by LocalNetworkOnline.current.collectAsStateWithLifecycle()
    failures.forEach { status ->
        FailedSource(status, recovery, held = !online && status.retriesOnReconnect(), onDismiss, onSelect)
    }
    if (!online && failures.any(SourceRunStatus::retriesOnReconnect)) {
        Text(
            OFFLINE_STATUS_CHIP,
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    ActionMenuDivider()
}

@Composable
private fun FailedSource(
    status: SourceRunStatus,
    recovery: SearchSourceRecovery,
    held: Boolean,
    onDismiss: () -> Unit,
    onSelect: (SourceKey) -> Unit,
) {
    val action = status.recovery(LocalSourceHealth.current, "Retry", recovery.onRetrySource, recovery.onOpenAccounts)
    val name = status.source.displayName()
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onSelect(status.source) }.heightIn(min = 48.dp).padding(start = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            SourceIcon(status.source)
        }
        Text(sourceStatusChipText(status), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        if (!held) {
            TextButton(
                enabled = recovery.retryEnabled || !action.retries,
                onClick = {
                    onDismiss()
                    action.run()
                },
                modifier = Modifier.semantics { contentDescription = "${action.label}: $name" },
            ) { Text(action.label) }
        }
    }
}
