package com.theoriacodex.app.checks

import com.theoriacodex.app.ui.backstack.AppScreen
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.components.TheoriaBottomSheet
import com.theoriacodex.app.ui.openFromInbox
import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.data.checks.CheckedUnit
import com.theoriacodex.data.checks.InboxRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal object InboxRequests {
    val requested = MutableStateFlow(false)
}

@Composable
internal fun InboxButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = INBOX_LABEL }) {
        Icon(Icons.Default.Inbox, contentDescription = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InboxSheet(shell: TheoriaShell, onDismiss: () -> Unit) {
    val container = shell.container
    val context = LocalContext.current
    val scope = shell.scope
    val store = container.data.uiRestoreRepository
    val units by remember(container) { container.observeUnits() }.collectAsStateWithLifecycle(null)
    val sectionsOpen by remember(store) { store.observeInboxSectionsOpen() }.collectAsStateWithLifecycle(null)
    LaunchedEffect(Unit) { cancelSkipped(context) }
    TheoriaBottomSheet(onDismissRequest = onDismiss) {
        val live = units ?: return@TheoriaBottomSheet
        val saved = sectionsOpen ?: return@TheoriaBottomSheet
        val sections = live.inboxSections(System.currentTimeMillis())
        if (sections.isEmpty()) {
            Text("Nothing new", Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
            return@TheoriaBottomSheet
        }
        LazyColumn(Modifier.fillMaxWidth()) {
            sections.forEach { (section, rows) ->
                val open = section.isOpen(saved)
                item(section) {
                    InboxHeading("${section.title} (${rows.size})", open) {
                        scope.launch { store.setInboxSectionOpen(section.name, !open) }
                    }
                }
                if (open) items(rows, key = { it.unit.id.value }) { row ->
                    InboxItem(
                        row,
                        kind = live.sectionOf(row.unit).kindLabel,
                        onOpen = {
                            scope.launch {
                                val destination = shell.destinationOf(row.unit, live)
                                onDismiss()
                                destination?.invoke()
                            }
                        },
                        onResume = { scope.launch { container.data.unitAlerts.engage(row.unit.id) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun InboxHeading(text: String, open: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(onClickLabel = if (open) "Collapse" else "Expand", onClick = onToggle)
            .semantics {
                heading()
                stateDescription = if (open) "Expanded" else "Collapsed"
            }
            .padding(start = 16.dp, end = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Icon(Icons.Default.ExpandMore, contentDescription = null, Modifier.size(20.dp).rotate(if (open) 0f else -90f), tint = color)
        Text(text, style = MaterialTheme.typography.titleSmall, color = color)
    }
}

private suspend fun TheoriaShell.destinationOf(unit: CheckedUnit, units: LiveUnits): (() -> Unit)? = when (unit.kind) {
    CheckUnitKind.SERIES -> units.series[unit.id]?.let { { backStack.push(AppScreen.Series(it.id)) } }
    CheckUnitKind.CREATOR -> container.data.settingsRepository.observeSettings().first().followedCreators
        .firstOrNull { it.membershipId == unit.members.first().key }?.let { { launchOpenCreator(it.creator) } }
    CheckUnitKind.SEARCH -> container.data.savedSearches.observeSavedSearches().first()
        .firstOrNull { it.id == unit.members.first().key }?.let { { openFromInbox(it) } }
}

@Composable
private fun InboxItem(row: InboxRow, kind: String, onOpen: () -> Unit, onResume: () -> Unit) {
    ListItem(
        headlineContent = { Text(row.unit.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (row.skipped) ({ Text(kind) }) else null,
        trailingContent = {
            if (row.skipped) TextButton(onClick = onResume) { Text("Resume updates") }
            else Text(row.unit.unread.toString())
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(start = 30.dp),
    )
}

private val InboxSection.kindLabel get() = when (this) {
    InboxSection.FOLLOWED -> "Creator"
    InboxSection.SEARCHES -> "Saved search"
    else -> title
}

private const val INBOX_LABEL = "Inbox"
