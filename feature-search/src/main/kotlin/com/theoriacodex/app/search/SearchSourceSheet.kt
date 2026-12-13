package com.theoriacodex.app.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.source.LocalSourceHealth
import com.theoriacodex.app.source.SourceIcon
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.LocalNetworkOnline
import com.theoriacodex.app.ui.components.ActionMenuDivider
import com.theoriacodex.app.ui.components.ActionMenuRow
import com.theoriacodex.app.ui.components.SourceHoldAction
import com.theoriacodex.app.ui.components.SourceSheet
import com.theoriacodex.app.ui.components.SourceSheetSelection
import com.theoriacodex.data.repository.SettingDestinations
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunStatus

internal class SearchSourceRecovery(
    val retryEnabled: Boolean = false,
    val onRetrySource: (SourceKey) -> Unit = {},
    val onOpenAccounts: (() -> Unit)? = null,
)

@Composable
internal fun SearchSourceSheet(
    selection: SourceSheetSelection,
    failures: List<SourceRunStatus>,
    recovery: SearchSourceRecovery,
    onModeSelected: (QueryMode) -> Unit,
    onSourcesSelected: (Set<SourceKey>) -> Unit,
    onTemporarySourceToggled: (SourceKey) -> Unit,
    onOpenSourceMix: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    SourceSheet(
        selection = selection,
        onPick = { source ->
            if (setOfNotNull(source) != selection.selected) {
                onModeSelected(source?.let { QueryMode.Source(it) } ?: QueryMode.Unified)
            }
        },
        onApply = { chosen ->
            if (chosen != selection.included || selection.unified && chosen.size == 1) onSourcesSelected(chosen)
        },
        onDismiss = onDismiss,
        hold = SourceHoldAction({ "Add or remove $it from Unified search" }, onTemporarySourceToggled),
        listedAbove = failures.mapTo(mutableSetOf(), SourceRunStatus::source),
        above = { pick -> FailedSources(failures, recovery, onDismiss, pick) },
        below = {
            if (onOpenSourceMix != null) {
                ActionMenuDivider()
                ActionMenuRow(Icons.Default.Tune, SettingDestinations.SourceMix.title) {
                    onDismiss()
                    onOpenSourceMix()
                }
            }
        },
    )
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
