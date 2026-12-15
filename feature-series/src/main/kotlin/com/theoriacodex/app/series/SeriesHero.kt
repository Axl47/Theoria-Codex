package com.theoriacodex.app.series

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SeriesStatus
import com.theoriacodex.domain.series.title
@Composable
internal fun SeriesHeroHeader(
    stored: StoredSeries,
    state: SeriesPageState,
    onToggleFollowed: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onShare: (() -> Unit)?,
    onOpenCover: () -> Unit,
    onCopyTitle: (String) -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        HeroBackdrop(stored.series, Modifier.matchParentSize())
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = SERIES_TOP_BAR_HEIGHT + 8.dp, start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SeriesCover(
                    stored.series,
                    Modifier
                        .width(HERO_COVER_WIDTH)
                        .testTag(HERO_COVER_TAG)
                        .clickable(role = Role.Image, onClickLabel = "View cover", onClick = onOpenCover),
                )
                HeroMetadata(stored.series, state.sourceName, onCopyTitle, Modifier.weight(1f))
            }
            HeroActionRow(
                followed = stored.followed,
                hasWebUrl = state.webUrl != null,
                onToggleFollowed = onToggleFollowed.takeIf { state.canFollow },
                onOpenInBrowser = onOpenInBrowser,
                onShare = onShare,
            )
        }
    }
}

@Composable
private fun HeroBackdrop(series: Series, modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    val request = rememberSeriesCoverRequest(series)
    val scrim = remember(background) {
        Brush.verticalGradient(
            0f to background.copy(alpha = 0.42f),
            0.55f to background.copy(alpha = 0.72f),
            1f to background,
        )
    }
    Box(modifier) {
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().blur(HERO_BLUR_RADIUS),
                contentScale = ContentScale.Crop,
            )
        }
        Box(Modifier.fillMaxSize().background(scrim))
    }
}

@Composable
private fun HeroMetadata(series: Series, sourceName: String, onCopyTitle: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = series.title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .pointerInput(series.title) { detectTapGestures(onLongPress = { onCopyTitle(series.title) }) }
                .semantics { onLongClick(label = "Copy title") { onCopyTitle(series.title); true } },
        )
        series.author?.let { author ->
            Text(
                text = author,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        series.status.label?.let { status ->
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (sourceName.isNotBlank()) {
            Text(
                text = sourceName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HeroActionRow(
    followed: Boolean,
    hasWebUrl: Boolean,
    onToggleFollowed: (() -> Unit)?,
    onOpenInBrowser: () -> Unit,
    onShare: (() -> Unit)?,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onToggleFollowed != null) FollowActionButton(followed, onToggleFollowed)
        if (hasWebUrl) HeroCircleAction(Icons.Default.Public, "Open in browser", onOpenInBrowser)
        if (onShare != null) HeroCircleAction(Icons.Default.Share, "Share", onShare)
    }
}

@Composable
private fun FollowActionButton(followed: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (followed) colors.secondaryContainer else colors.surfaceContainerHigh,
        contentColor = if (followed) colors.onSecondaryContainer else colors.onSurface,
        modifier = Modifier.height(ACTION_BUTTON_HEIGHT).semantics { selected = followed },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (followed) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = if (followed) "Following" else "Follow",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun HeroCircleAction(icon: ImageVector, contentDescription: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.7f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.size(ACTION_BUTTON_HEIGHT),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun ContinueReadingButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .height(48.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun continueLabel(started: Boolean, entry: StoredSeriesEntry, kind: SeriesKind): String =
    if (started) "Continue ${kind.words.doing} ${entry.entry.title}" else "Start ${kind.words.doing}"

private val SeriesStatus.label: String?
    get() = when (this) {
        SeriesStatus.UNKNOWN -> null
        SeriesStatus.ONGOING -> "Ongoing"
        SeriesStatus.COMPLETED -> "Completed"
        SeriesStatus.LICENSED -> "Licensed"
        SeriesStatus.PUBLISHING_FINISHED -> "Finished"
        SeriesStatus.CANCELLED -> "Cancelled"
        SeriesStatus.ON_HIATUS -> "Hiatus"
        SeriesStatus.UPCOMING -> "Upcoming"
    }

internal const val HERO_COVER_TAG = "Series hero cover"
private val HERO_COVER_WIDTH = 108.dp
private val HERO_BLUR_RADIUS = 20.dp
private val ACTION_BUTTON_HEIGHT = 44.dp
