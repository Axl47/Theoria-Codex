package com.theoriacodex.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.LocalSourceHealth
import com.theoriacodex.app.source.SourceIcon
import com.theoriacodex.app.source.SourceLetterIcon
import com.theoriacodex.app.source.SourcePresentationGroup
import com.theoriacodex.app.source.displayName
import com.theoriacodex.domain.model.SourceKey

class SourceSheetSelection(
    val sources: List<SourceKey>,
    val selected: Set<SourceKey>,
    unifiedSources: Set<SourceKey>,
) {
    val unified: Boolean get() = selected.isEmpty()
    val included: Set<SourceKey> = selected.ifEmpty { unifiedSources }
}

class SourceHoldAction(val label: (sourceName: String) -> String, val onHold: (SourceKey) -> Unit)

private class SourceListState {
    var checked by mutableStateOf<Set<SourceKey>?>(null)
    var folder by mutableStateOf<SourcePresentationGroup?>(null)
}

@Composable
fun DropdownChip(onClick: () -> Unit, onClickLabel: String, modifier: Modifier = Modifier, label: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = AssistChipDefaults.shape,
        border = AssistChipDefaults.assistChipBorder(enabled = true),
        modifier = modifier.semantics { onClick(label = onClickLabel, action = null) },
    ) {
        Row(
            Modifier.heightIn(min = 32.dp).padding(start = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(Modifier.weight(1f, fill = false)) {
                ProvideTextStyle(MaterialTheme.typography.labelLarge, label)
            }
            Icon(Icons.Default.ArrowDropDown, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun SourceSheet(
    selection: SourceSheetSelection,
    onPick: (SourceKey?) -> Unit,
    onApply: (Set<SourceKey>) -> Unit,
    onDismiss: () -> Unit,
    hold: SourceHoldAction? = null,
    listedAbove: Set<SourceKey> = emptySet(),
    above: @Composable ColumnScope.(pick: (SourceKey) -> Unit) -> Unit = {},
    below: @Composable ColumnScope.() -> Unit = {},
) {
    val list = remember { SourceListState() }
    val health = LocalSourceHealth.current
    fun submit(source: SourceKey?, accept: () -> Unit) {
        onDismiss()
        if (source != null && source != selection.selected.singleOrNull() && health.onPick(source)) return
        accept()
    }
    val pick: (SourceKey?) -> Unit = { source -> submit(source) { onPick(source) } }
    ExpandedBottomSheet(onDismiss) {
        SourceSheetHeader(canSelectSeveral = list.checked == null) {
            list.checked = selection.included.intersect(selection.sources.toSet())
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val browsingRoot = list.checked == null && list.folder == null
            if (browsingRoot) above(pick)
            SourceList(selection, list, pick, hold, if (browsingRoot) listedAbove else emptySet())
            if (browsingRoot) below()
        }
        list.checked?.let { checked ->
            val chosen = checked.intersect(selection.sources.toSet())
            SelectionActions(chosen.size, onCancel = { list.checked = null }) {
                submit(chosen.singleOrNull()) { onApply(chosen) }
            }
        }
    }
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
    selection: SourceSheetSelection,
    list: SourceListState,
    onPick: (SourceKey?) -> Unit,
    hold: SourceHoldAction?,
    listedAbove: Set<SourceKey>,
) {
    val folders = sourceFolders(selection.sources)
    val folder = list.folder?.takeIf(folders::containsKey)
    if (folder != null) {
        BackHandler { list.folder = null }
        ActionMenuRow(Icons.AutoMirrored.Filled.ArrowBack, "Back to sources") { list.folder = null }
        folders.getValue(folder).forEach { SourceChoice(it, selection, list, onPick, hold) }
        return
    }
    if (list.checked == null) {
        SourceSheetRow(
            label = "Unified",
            selected = selection.unified,
            icon = { SourceLetterIcon(COMBINED_SOURCES_MARK) },
            modifier = Modifier.clickable(role = Role.Button) { onPick(null) },
        )
    }
    val folded = folders.values.flatten().toSet()
    selection.sources.filterNot { it in folded || it in listedAbove }.forEach {
        SourceChoice(it, selection, list, onPick, hold)
    }
    folders.forEach { (group, members) ->
        SourceFolder(group, members, list.checked ?: selection.included) { list.folder = group }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SourceChoice(
    source: SourceKey,
    selection: SourceSheetSelection,
    list: SourceListState,
    onPick: (SourceKey?) -> Unit,
    hold: SourceHoldAction?,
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
            onLongClickLabel = hold?.label?.invoke(name),
            onClick = { onPick(source) },
            onLongClick = hold?.let { { it.onHold(source) } },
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
            else if (selected && !selection.unified) SourceCheck()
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
