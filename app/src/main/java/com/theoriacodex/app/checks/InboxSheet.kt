package com.theoriacodex.app.checks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.AppRoute
import com.theoriacodex.app.ui.TheoriaShell
import com.theoriacodex.app.ui.openSavedSearch
import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.data.checks.CheckedUnit
import com.theoriacodex.data.checks.InboxRow
import com.theoriacodex.data.checks.inboxRows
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
    val scope = rememberCoroutineScope()
    val units by remember(container) { container.observeUnits() }.collectAsStateWithLifecycle(null)
    var skippedOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { cancelSkipped(context) }
    val rows = units?.let { inboxRows(it.units, it.alerts, System.currentTimeMillis()) }.orEmpty()
    val (skipped, fresh) = rows.partition { it.skipped }
    fun open(unit: CheckedUnit) = scope.launch {
        val destination: (() -> Unit)? = when (unit.kind) {
            CheckUnitKind.SERIES -> units?.series?.get(unit.id)?.let { { shell.navController.navigate(AppRoute.series(it.id)) } }
            CheckUnitKind.CREATOR -> container.data.settingsRepository.observeSettings().first().followedCreators
                .firstOrNull { it.membershipId == unit.members.first().key }?.let { { shell.launchOpenCreator(it.creator) } }
            CheckUnitKind.SEARCH -> container.data.savedSearches.observeSavedSearches().first()
                .firstOrNull { it.id == unit.members.first().key }?.let { { shell.openSavedSearch(it) } }
        }
        onDismiss()
        destination?.invoke()
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        if (units == null) Unit
        else if (rows.isEmpty()) Text("Nothing new", Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
        else LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            items(fresh, key = { it.unit.id.value }) { row -> InboxItem(row, onClick = { open(row.unit) }) }
            if (skipped.isNotEmpty()) {
                item("skipped-heading") {
                    Text(
                        "Skipped (${skipped.size})",
                        Modifier.fillMaxWidth().clickable { skippedOpen = !skippedOpen }.padding(horizontal = 16.dp, vertical = 12.dp)
                            .semantics { stateDescription = if (skippedOpen) "Expanded" else "Collapsed" },
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                if (skippedOpen) items(skipped, key = { it.unit.id.value }) { row ->
                    InboxItem(row, onClick = { open(row.unit) }) {
                        TextButton(onClick = { scope.launch { container.data.unitAlerts.engage(row.unit.id) } }) { Text("Resume updates") }
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxItem(row: InboxRow, onClick: () -> Unit, trailing: @Composable (() -> Unit)? = null) {
    ListItem(
        headlineContent = { Text(row.unit.title, maxLines = 1) },
        supportingContent = { Text(row.unit.kind.label) },
        trailingContent = trailing ?: { Text(row.unit.unread.toString()) },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    )
}

private val CheckUnitKind.label get() = when (this) {
    CheckUnitKind.SERIES -> "Series"
    CheckUnitKind.CREATOR -> "Creator"
    CheckUnitKind.SEARCH -> "Saved search"
}

private const val INBOX_LABEL = "Inbox"
