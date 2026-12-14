package com.theoriacodex.app.recents

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.resume.InProgressItem
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.components.PostThumbnail
import com.theoriacodex.app.ui.formatTimelineTime
import com.theoriacodex.data.repository.RecentActivityEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.title

class RecentsInProgress(
    val items: List<InProgressItem> = emptyList(),
    val onResume: (InProgressItem) -> Unit = {},
    val onHide: (InProgressItem) -> Unit = {},
)

internal fun List<InProgressItem>.shownFor(source: SourceKey?): List<InProgressItem> =
    filter { source == null || it.source == source }.take(IN_PROGRESS_LIMIT)

internal fun List<RecentActivityEntry>.withoutInProgress(items: List<InProgressItem>): List<RecentActivityEntry> {
    val ids = items.filterIsInstance<InProgressItem.Gallery>().mapTo(HashSet()) { it.entry.post.id }
    return filterNot { it is RecentActivityEntry.Watched && it.entry.post.id in ids }
}

@Composable
internal fun InProgressSection(
    items: List<InProgressItem>,
    onResume: (InProgressItem) -> Unit,
    onHide: (InProgressItem) -> Unit,
    onLongPress: (Post, RecentPostSection) -> Unit,
) {
    Column(Modifier.testTag(IN_PROGRESS_TAG)) {
        RecentsDayHeading("In progress")
        items.forEach { item -> InProgressRow(item, onResume, onHide, onLongPress) }
    }
}

@Composable
private fun InProgressRow(
    item: InProgressItem,
    onResume: (InProgressItem) -> Unit,
    onHide: (InProgressItem) -> Unit,
    onLongPress: (Post, RecentPostSection) -> Unit,
) {
    val title = item.title()
    val gallery = item as? InProgressItem.Gallery
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).combinedClickable(
            onClick = { onResume(item) },
            onLongClick = gallery?.let { { onLongPress(it.entry.post, it.entry.section) } },
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            when (item) {
                is InProgressItem.Gallery -> PostThumbnail(item.entry.post, Modifier.size(56.dp).clip(MaterialTheme.shapes.small))
                is InProgressItem.Chapter -> Icon(
                    if (item.source.seriesKind == SeriesKind.ANIME) Icons.Default.PlayCircle else Icons.Default.AutoStories,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                item.detail(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            item.fraction()?.let { fraction ->
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp),
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }
        }
        IconButton(onClick = { onHide(item) }) { Icon(Icons.Default.Close, "Hide $title") }
    }
}

private fun InProgressItem.fraction(): Float? = when (this) {
    is InProgressItem.Gallery -> mediaNumber.toFloat() / pageCount
    is InProgressItem.Chapter -> with(resumable.entry) { length?.takeIf { position in 1..it }?.let { position.toFloat() / it } }
}

private fun InProgressItem.title(): String = when (this) {
    is InProgressItem.Gallery -> entry.post.let { it.title?.takeIf(String::isNotBlank) ?: it.authorName ?: it.id.source.displayName() }
    is InProgressItem.Chapter -> resumable.series.title
}

internal fun InProgressItem.detail(): String = when (this) {
    is InProgressItem.Gallery -> "Page $mediaNumber of $pageCount"
    is InProgressItem.Chapter -> listOfNotNull(resumable.entry.entry.title, resumable.entry.progress(source.seriesKind)).joinToString(" · ")
}

private fun StoredSeriesEntry.progress(kind: SeriesKind): String? {
    if (position <= 0) return null
    val total = length?.takeIf { it >= position }
    return if (kind == SeriesKind.ANIME) {
        listOfNotNull(formatTimelineTime(position), total?.let(::formatTimelineTime)).joinToString(" / ")
    } else {
        listOfNotNull("Page $position", total?.toString()).joinToString(" of ")
    }
}

internal const val IN_PROGRESS_LIMIT = 3
internal const val IN_PROGRESS_TAG = "history-in-progress"
