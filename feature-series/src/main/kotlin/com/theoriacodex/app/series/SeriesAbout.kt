package com.theoriacodex.app.series

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.domain.series.Series
@Composable
internal fun SeriesAbout(series: Series, onSearchGenre: ((String) -> Unit)?) {
    val description = series.description
    val hasGenres = series.genres.isNotEmpty()
    if (description == null && !hasGenres) return
    var expanded by rememberSaveable(series.id) { mutableStateOf(false) }
    var overflowed by remember(description) { mutableStateOf(false) }
    val expandable = overflowed || hasGenres || expanded
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable(enabled = expandable, role = Role.Button) { expanded = !expanded }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("About this series", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (description != null) {
            AboutDescriptionBlock(
                description = description,
                expanded = expanded,
                showMoreAffordance = !expanded && (overflowed || hasGenres),
                onOverflowDetected = { overflowed = it },
            )
        }
        if (expanded && hasGenres) {
            SeriesGenreChips(series.genres, onSearchGenre)
        }
        if (expanded || (description == null && hasGenres)) {
            AboutExpandToggle(expanded = expanded, modifier = Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun AboutDescriptionBlock(
    description: String,
    expanded: Boolean,
    showMoreAffordance: Boolean,
    onOverflowDetected: (Boolean) -> Unit,
) {
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth()) {
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else DESCRIPTION_LINES,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) onOverflowDetected(it.hasVisualOverflow) },
        )
        if (showMoreAffordance) {
            val fade = remember(background) {
                Brush.horizontalGradient(0f to Color.Transparent, 0.35f to background, 1f to background)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(fade)
                    .padding(start = 28.dp),
            ) {
                AboutExpandToggle(expanded = false)
            }
        }
    }
}

@Composable
private fun AboutExpandToggle(expanded: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = if (expanded) "Less" else "More",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(18.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SeriesGenreChips(genres: List<String>, onSearchGenre: ((String) -> Unit)?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        genres.forEach { genre ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = if (onSearchGenre != null) Modifier.clickable(role = Role.Button) { onSearchGenre(genre) } else Modifier,
            ) {
                Text(
                    text = genre,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private const val DESCRIPTION_LINES = 3
