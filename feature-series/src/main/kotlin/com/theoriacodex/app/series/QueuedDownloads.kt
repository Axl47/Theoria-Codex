package com.theoriacodex.app.series

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.ui.components.ExpandedBottomSheet
import com.theoriacodex.app.ui.components.SheetHeader
import com.theoriacodex.data.repository.DownloadHold
import com.theoriacodex.data.repository.QueueProgress
import com.theoriacodex.data.repository.QueuedEntry
import com.theoriacodex.data.repository.QueuedRun
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull

@Composable
internal fun rememberDownloadRing(progressFlow: StateFlow<QueueProgress?>?, onClick: () -> Unit): (@Composable () -> Unit)? {
    val progress = (progressFlow ?: return null).collectAsStateWithLifecycle()
    val latestOnClick by rememberUpdatedState(onClick)
    val shown by remember(progress) { derivedStateOf { progress.value != null } }
    val ring: @Composable () -> Unit = remember(progress) { { DownloadRing(progress) { latestOnClick() } } }
    return ring.takeIf { shown }
}

@Composable
internal fun DownloadRing(progress: State<QueueProgress?>, onClick: () -> Unit) {
    val counts by remember(progress) { derivedStateOf { progress.value?.let { it.done to it.total } } }
    val (done, total) = counts ?: return
    val track = MaterialTheme.colorScheme.outlineVariant
    val filled = MaterialTheme.colorScheme.primary
    IconButton(onClick = onClick, modifier = Modifier.semantics { stateDescription = "$done of $total done" }) {
        Box(
            Modifier.size(26.dp).drawBehind {
                val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
                val inset = stroke.width / 2
                val arc = Size(size.width - stroke.width, size.height - stroke.width)
                drawArc(track, 0f, FULL_TURN, useCenter = false, topLeft = Offset(inset, inset), size = arc, style = stroke)
                val share = progress.value?.share ?: 0f
                if (share > 0f) drawArc(filled, TOP, FULL_TURN * share, useCenter = false, topLeft = Offset(inset, inset), size = arc, style = stroke)
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.ArrowDownward, contentDescription = DOWNLOADS, modifier = Modifier.size(14.dp), tint = filled)
        }
    }
}

@Composable
internal fun QueuedDownloads(viewModel: SeriesTabViewModel, onOpenSeries: (SeriesId) -> Unit, onDismiss: () -> Unit) {
    val queue = viewModel.downloadQueue ?: return
    val runs by remember(queue) { queue.runs.filterNotNull() }.collectAsStateWithLifecycle(initialValue = queue.runs.value)
    val progress = queue.progress.collectAsStateWithLifecycle()
    val shown = runs ?: return
    if (shown.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    DownloadsSheet(
        runs = shown,
        fraction = { progress.value?.fraction },
        actions = DownloadsSheetActions(
            onOpenSeries = {
                onDismiss()
                onOpenSeries(it)
            },
            onCancel = viewModel::cancelDownload,
            onCancelAll = viewModel::cancelDownloads,
            onDismiss = onDismiss,
        ),
    )
}

internal class DownloadsSheetActions(
    val onOpenSeries: (SeriesId) -> Unit,
    val onCancel: (SeriesId, String) -> Unit,
    val onCancelAll: () -> Unit,
    val onDismiss: () -> Unit,
)

@Composable
internal fun DownloadsSheet(runs: List<QueuedRun>, fraction: () -> Float?, actions: DownloadsSheetActions) {
    val list = rememberLazyListState()
    SideEffect { if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0) }
    ExpandedBottomSheet(onDismiss = actions.onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            SheetHeader(DOWNLOADS, closeDescription = "Close", onDismiss = actions.onDismiss) {
                TextButton(onClick = actions.onCancelAll) { Text("Cancel all") }
            }
        }
        val wifi = runs.firstOrNull { it.waitsForWifi }
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            runs.forEach { run ->
                if (run === wifi) {
                    item(key = "wifi") {
                        Text(
                            "Waiting for Wi-Fi",
                            Modifier.animateItem().padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item(key = "series ${run.series} ${run.entries.last().address}") {
                    SeriesTitleRow(run.title, Modifier.animateItem()) { actions.onOpenSeries(run.series) }
                }
                items(run.entries, key = { "entry ${run.series} ${it.address}" }) { entry ->
                    QueuedEntryRow(entry, fraction, onCancel = { actions.onCancel(run.series, entry.address) }, Modifier.animateItem())
                }
            }
        }
    }
}

@Composable
private fun SeriesTitleRow(title: String, modifier: Modifier, onClick: () -> Unit) {
    Text(
        title,
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 16.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun QueuedEntryRow(entry: QueuedEntry, fraction: () -> Float?, onCancel: () -> Unit, modifier: Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text(entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            entry.hold?.let { Text(it.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (entry.fetching) FetchingBar(fraction)
        }
        IconButton(onClick = onCancel) {
            Icon(Icons.Default.Close, contentDescription = "Cancel ${entry.title}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FetchingBar(fraction: () -> Float?) {
    val latest by rememberUpdatedState(fraction)
    val measured by remember { derivedStateOf { latest() != null } }
    val bar = Modifier.fillMaxWidth().padding(top = 6.dp)
    if (measured) LinearProgressIndicator(progress = { latest() ?: 0f }, bar) else LinearProgressIndicator(bar)
}

private val DownloadHold.label: String
    get() = when (this) {
        DownloadHold.RETRYING -> "Retrying"
        DownloadHold.SOURCE_OFF -> "Extension off"
    }

internal const val DOWNLOADS = "Downloads"
private const val FULL_TURN = 360f
private const val TOP = -90f
