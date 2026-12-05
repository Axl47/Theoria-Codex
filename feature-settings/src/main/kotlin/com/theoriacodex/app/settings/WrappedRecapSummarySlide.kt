package com.theoriacodex.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.media.PostFormat
import com.theoriacodex.app.media.postFormat
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.statistics.WrappedSlide

@Composable
internal fun WrappedSummarySlide(slide: WrappedSlide.Summary, onCompareYear: (Int) -> Unit) {
    var hideArtwork by rememberSaveable { mutableStateOf(false) }
    WrappedSlideColumn {
        WrappedSummaryCard(slide, hideArtwork)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { hideArtwork = !hideArtwork }, Modifier.weight(1f)) {
                Text(if (hideArtwork) "Show artwork" else "Hide artwork")
            }
            Button(onClick = { onCompareYear(slide.year) }, Modifier.weight(1f)) { Text("Compare ${slide.year}") }
        }
    }
}

@Composable
private fun WrappedSummaryCard(slide: WrappedSlide.Summary, hideArtwork: Boolean) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MaterialTheme.colorScheme.surface)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column {
            Text(
                "${slide.year}",
                style = MaterialTheme.typography.displaySmall.tabular(),
                fontWeight = FontWeight.SemiBold,
            )
            WrappedCaption("Theoria, ${slide.profileName}")
        }
        val art = slide.artPosts.filter { postFormat(it) == PostFormat.STILL }.take(SUMMARY_ART_TILES)
        if (!hideArtwork && art.isNotEmpty()) {
            Row(Modifier.testTag(SUMMARY_ART_TAG), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                art.forEach { post -> WrappedStillImage(post, Modifier.weight(1f).aspectRatio(1f)) }
                repeat(SUMMARY_ART_TILES - art.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        WrappedSummaryMetrics(summaryMetrics(slide))
        Column {
            slide.topCodexName?.let { WrappedHairlineRow("Top Codex", it) }
            if (slide.topTags.isNotEmpty()) WrappedHairlineRow("Top tags", slide.topTags.joinToString(", "))
            slide.topCreator?.let { WrappedHairlineRow("Top creator", it) }
            slide.topSource?.let { WrappedHairlineRow("Top source", it.displayName()) }
        }
    }
}

@Composable
private fun WrappedSummaryMetrics(metrics: List<Pair<String, String>>) {
    if (metrics.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        metrics.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(value, style = MaterialTheme.typography.headlineSmall.tabular(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        WrappedCaption(label)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun summaryMetrics(slide: WrappedSlide.Summary): List<Pair<String, String>> = listOfNotNull(
    slide.totalForegroundMs.takeIf { it > 0L }?.let { "Time in app" to formatStatsDuration(it) },
    slide.savedPostCount.takeIf { it > 0 }?.let { "Posts saved" to formatCount(it) },
    slide.watchedPostCount.takeIf { it > 0L }?.let { "Posts watched" to formatCount(it) },
    slide.chaptersRead.takeIf { it > 0 }?.let { "Chapters read" to formatCount(it) },
    slide.episodesWatched.takeIf { it > 0 }?.let { "Episodes watched" to formatCount(it) },
    slide.likedPostCount.takeIf { it > 0 }?.let { "Posts liked" to formatCount(it) },
).take(SUMMARY_METRICS)

internal const val SUMMARY_ART_TAG = "wrapped-summary-art"
private const val SUMMARY_ART_TILES = 4
private const val SUMMARY_METRICS = 4
