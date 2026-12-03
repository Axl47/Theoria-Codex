package com.theoriacodex.app.series

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.formatTimelineTime
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.series.SeriesKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

data class SharedEntryFocus(
    val entryAddress: String? = null,
    val entryNumber: Float? = null,
    val page: Int? = null,
    val positionSeconds: Long? = null,
) {
    val hasTarget: Boolean get() = entryAddress != null || entryNumber != null
}

fun matchSharedEntry(entries: List<StoredSeriesEntry>, focus: SharedEntryFocus): StoredSeriesEntry? {
    focus.entryAddress?.let { address -> entries.firstOrNull { it.entry.address == address } }?.let { return it }
    val number = focus.entryNumber?.takeIf { it.isFinite() && it >= 0f } ?: return null
    return entries.singleOrNull { it.entry.number == number }
}

fun formatSharedSpot(kind: SeriesKind, focus: SharedEntryFocus): String? = when (kind) {
    SeriesKind.MANGA -> focus.page?.takeIf { it >= 1 }?.let { "Page $it" }
    SeriesKind.ANIME -> focus.positionSeconds?.takeIf { it > 0 }?.let { formatTimelineTime(it * 1000L) }
}

fun sharedEntrySpot(kind: SeriesKind, focus: SharedEntryFocus): String? = listOfNotNull(
    focus.entryNumber?.takeIf { it.isFinite() && it >= 0f }?.let { number ->
        "${kind.words.one.replaceFirstChar(Char::titlecase)} ${if (number % 1f == 0f) number.toLong() else number}"
    },
    formatSharedSpot(kind, focus),
).joinToString(" · ").ifEmpty { null }

internal fun sharedLabel(kind: SeriesKind, focus: SharedEntryFocus): String =
    listOfNotNull(SHARED, formatSharedSpot(kind, focus)).joinToString(" · ")

internal fun pendingSharedLabel(kind: SeriesKind, focus: SharedEntryFocus): String =
    sharedEntrySpot(kind, focus)?.let { "$SHARED · $it" } ?: "$SHARED ${kind.words.one}"

enum class SharedEntryOpened { NOT_OPENED, TRACKED, PEEK }

internal class SharedEntryActions(
    val focus: SharedEntryFocus?,
    private val dismiss: State<() -> Unit>,
    private val openShared: State<(suspend (String, SharedEntryFocus) -> SharedEntryOpened)?>,
    private val openEntry: State<(String) -> Unit>,
    private val scope: CoroutineScope,
) {
    private var opening = false

    fun onDismiss() = dismiss.value()

    fun open(address: String) {
        val open = openShared.value
        if (open == null || focus == null) {
            onDismiss()
            openEntry.value(address)
            return
        }
        if (opening) return
        opening = true
        scope.launch {
            try {
                if (open(address, focus) == SharedEntryOpened.TRACKED) onDismiss()
            } finally {
                opening = false
            }
        }
    }
}

@Composable
internal fun rememberSharedEntryActions(
    focus: SharedEntryFocus?,
    onDismiss: () -> Unit,
    onOpenShared: (suspend (String, SharedEntryFocus) -> SharedEntryOpened)?,
    onOpenEntry: (String) -> Unit,
): SharedEntryActions {
    val scope = rememberCoroutineScope()
    val dismiss = rememberUpdatedState(onDismiss)
    val openShared = rememberUpdatedState(onOpenShared)
    val openEntry = rememberUpdatedState(onOpenEntry)
    return remember(focus, scope) { SharedEntryActions(focus, dismiss, openShared, openEntry, scope) }
}

internal sealed interface SharedEntryShown {
    data class Visible(val entry: StoredSeriesEntry, val label: String) : SharedEntryShown

    data class Hidden(val entry: StoredSeriesEntry, val label: String) : SharedEntryShown

    data object NotFound : SharedEntryShown
}

internal fun sharedEntryShown(state: SeriesPageState, focus: SharedEntryFocus?): SharedEntryShown? {
    if (focus == null || !focus.hasTarget) return null
    val matched = matchSharedEntry(state.entries, focus)
    val exact = matched?.entry?.address == focus.entryAddress
    val label = sharedLabel(state.kind, if (exact) focus else focus.copy(page = null, positionSeconds = null))
    return when {
        matched == null -> SharedEntryShown.NotFound.takeIf {
            !state.refreshing && !state.sourceMissing && state.failure == null && state.entries.isNotEmpty()
        }
        state.visibleEntries.any { it.entry.address == matched.entry.address } -> SharedEntryShown.Visible(matched, label)
        else -> SharedEntryShown.Hidden(matched, label)
    }
}

@Composable
internal fun SharedEntryNotice(text: String, onDismiss: () -> Unit, onOpen: (() -> Unit)? = null) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 12.dp)) {
                Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (onOpen != null) TextButton(onClick = onOpen) { Text("Open") }
            IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Dismiss") }
        }
    }
}

internal const val SHARED = "Shared"
