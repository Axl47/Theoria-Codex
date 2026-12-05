package com.theoriacodex.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.theoriacodex.domain.model.Post

@Composable
fun SeasonalWrappedBannerCard(year: Int, subtitle: String, coverPosts: List<Post>, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(onClick = onOpen).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WrappedBannerMosaic(coverPosts)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Your $year in Theoria", style = MaterialTheme.typography.titleMedium.tabular())
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WrappedBannerMosaic(posts: List<Post>) {
    val tiles = posts.take(BANNER_TILES)
    Column(Modifier.size(BANNER_MOSAIC_SIZE).clip(WrappedMediaShape), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        (0 until BANNER_TILES).chunked(2).forEach { row ->
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                row.forEach { index ->
                    val post = tiles.getOrNull(index)
                    val tile = Modifier.weight(1f).fillMaxHeight()
                    if (post != null) {
                        WrappedStillImage(post, tile, RoundedCornerShape(0.dp))
                    } else {
                        Box(tile.background(MaterialTheme.colorScheme.surfaceVariant))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuietWrappedRow(availableYears: List<Int>, onOpenYear: (Int) -> Unit) {
    if (availableYears.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Yearly recaps", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            availableYears.forEach { year ->
                SuggestionChip(onClick = { onOpenYear(year) }, label = { Text("$year", style = MaterialTheme.typography.labelLarge.tabular()) })
            }
        }
    }
}

private const val BANNER_TILES = 4
private val BANNER_MOSAIC_SIZE = 64.dp
