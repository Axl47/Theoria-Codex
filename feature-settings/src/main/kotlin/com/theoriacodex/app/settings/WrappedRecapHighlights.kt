package com.theoriacodex.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.theoriacodex.app.series.rememberSeriesCoverRequest
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.statistics.WrappedCodexHighlight
import com.theoriacodex.app.statistics.WrappedRevisitedPost
import com.theoriacodex.app.statistics.WrappedSeriesHighlight
import com.theoriacodex.app.statistics.WrappedSlide
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.series.SeriesKind

@Composable
internal fun WrappedTopCodexSlide(slide: WrappedSlide.TopCodex, environment: FeedCardEnvironment, onOpenPost: (PostId) -> Unit) {
    val top = slide.top
    WrappedSlideColumn {
        WrappedSlideTitle("Most-visited Codex")
        Text(top.name, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
        WrappedCaption(codexSummary(top))
        val covers = top.coverPosts.take(TOP_CODEX_COVERS)
        if (covers.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                covers.forEach { post ->
                    WrappedLivePost(post, environment, { onOpenPost(post.id) }, Modifier.weight(1f).aspectRatio(COLLAGE_ASPECT))
                }
                repeat(TOP_CODEX_COVERS - covers.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (slide.runnersUp.isNotEmpty()) WrappedCodexRunnersUp(top, slide.runnersUp)
    }
}

@Composable
private fun codexSummary(codex: WrappedCodexHighlight): String = listOfNotNull(
    codex.watchingMs.takeIf { it > 0L }?.let { "${formatStatsDuration(it)} watched" },
    codex.opens.takeIf { it > 0L }?.let { "${formatCount(it)} ${plural(it, "open")}" },
    codex.savedInYear.takeIf { it > 0 }?.let { "${formatCount(it)} added" },
).joinToString(" · ")

@Composable
private fun WrappedCodexRunnersUp(top: WrappedCodexHighlight, runnersUp: List<WrappedCodexHighlight>) {
    val byTime = top.watchingMs > 0L
    val max = (if (byTime) top.watchingMs else top.savedInYear.toLong()).coerceAtLeast(1L)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        runnersUp.forEachIndexed { index, codex ->
            val metric = if (byTime) codex.watchingMs else codex.savedInYear.toLong()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WrappedRank(index + 2)
                    Text(
                        codex.name,
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    WrappedCaption(if (byTime) formatStatsDuration(metric) else "${formatCount(metric)} added")
                }
                WrappedMeter(metric.toFloat() / max, StatsPalette.Codex)
            }
        }
    }
}

@Composable
private fun WrappedRank(rank: Int) {
    Text(
        "$rank",
        Modifier.width(28.dp),
        style = MaterialTheme.typography.titleMedium.tabular(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun WrappedMostRevisitedSlide(slide: WrappedSlide.MostRevisited, environment: FeedCardEnvironment, onOpenPost: (PostId) -> Unit) {
    WrappedSlideColumn {
        WrappedSlideTitle("Most revisited")
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            slide.posts.forEachIndexed { index, revisited -> WrappedRevisitedRow(index + 1, revisited, environment, onOpenPost) }
        }
    }
}

@Composable
private fun WrappedRevisitedRow(rank: Int, revisited: WrappedRevisitedPost, environment: FeedCardEnvironment, onOpenPost: (PostId) -> Unit) {
    val featured = revisited.featured
    val postId = wrappedPostId(featured)
    val open = postId?.let { { onOpenPost(it) } }
    val source = postId?.source?.displayName()
    Row(
        Modifier.fillMaxWidth().then(if (open != null) Modifier.clickable(onClick = open) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WrappedRank(rank)
        WrappedPostMedia(featured, environment, null, Modifier.size(56.dp).clearAndSetSemantics {})
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                featured.label ?: source.orEmpty(),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            WrappedCaption(
                listOfNotNull(
                    source.takeIf { featured.label != null },
                    "${formatCount(revisited.opens)} ${plural(revisited.opens, "open")}",
                    revisited.viewingMs.takeIf { it > 0L }?.let(::formatStatsDuration),
                ).joinToString(" · "),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrappedTagsSlide(slide: WrappedSlide.Tags) {
    WrappedSlideColumn {
        WrappedSlideTitle("Tags & creators")
        if (slide.distinctiveTags.isNotEmpty()) {
            val max = slide.distinctiveTags.maxOf { it.postCount }.coerceAtLeast(1)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                slide.distinctiveTags.forEach { tag ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row {
                            Text(tag.tag, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            WrappedCaption("${formatCount(tag.postCount)} ${plural(tag.postCount, "post")}")
                        }
                        WrappedMeter(tag.postCount.toFloat() / max, StatsPalette.Reading)
                    }
                }
            }
        }
        WrappedCreatorContrast(slide)
        if (slide.quarters.isNotEmpty()) {
            WrappedSlideTitle("Top tag each quarter")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
                slide.quarters.forEach { quarter ->
                    WrappedNoteCard("Q${quarter.quarter}", quarter.tag, "${formatCount(quarter.postCount)} ${plural(quarter.postCount, "save")}", Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun WrappedCreatorContrast(slide: WrappedSlide.Tags) {
    val creator = slide.topCreator
    val contrast = slide.sourceContrast
    if (creator == null && contrast == null) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        creator?.let {
            WrappedNoteCard("Top saved creator", it.name, "${formatCount(it.postCount)} ${plural(it.postCount, "post")}", Modifier.weight(1f))
        }
        contrast?.let {
            WrappedNoteCard("Watched vs. saved", "${it.watched.displayName()} watched", "${it.saved.displayName()} saved", Modifier.weight(1f))
        }
    }
}

@Composable
private fun WrappedNoteCard(label: String, value: String, detail: String?, modifier: Modifier) {
    Column(
        modifier.clip(WrappedTileShape).background(MaterialTheme.colorScheme.surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        detail?.let { WrappedCaption(it) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrappedSeriesSlide(slide: WrappedSlide.SeriesHistory) {
    val words = SeriesWords.of(slide.kind)
    WrappedSlideColumn {
        WrappedSlideTitle(words.title, words.accent)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WrappedStatTile(formatCount(slide.entriesRead), words.entriesLabel, Modifier.weight(1f), words.accent)
            WrappedStatTile(formatCount(slide.seriesCount), words.seriesLabel, Modifier.weight(1f))
            slide.timeMs?.let { WrappedStatTile(formatStatsDuration(it), "Time in Theoria", Modifier.weight(1f)) }
        }
        WrappedSeriesHero(slide.hero, words)
        if (slide.runnersUp.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                slide.runnersUp.forEachIndexed { index, highlight ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        WrappedRank(index + 2)
                        Text(highlight.series.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        WrappedCaption(formatCount(highlight.entriesRead))
                    }
                }
            }
        }
        if (slide.topGenres.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                slide.topGenres.forEach { genre -> WrappedChip(genre, words.accent) }
            }
        }
        if (slide.sharedAcrossProfiles) WrappedCaption("Shared across profiles")
    }
}

@Composable
private fun WrappedSeriesHero(hero: WrappedSeriesHighlight, words: SeriesWords) {
    val cover = rememberSeriesCoverRequest(hero.series)
    Row(
        Modifier.fillMaxWidth().clip(WrappedTileShape).background(MaterialTheme.colorScheme.surface).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(88.dp).aspectRatio(SERIES_COVER_ASPECT).clip(WrappedMediaShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
            if (cover != null) AsyncImage(cover, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("#1", style = MaterialTheme.typography.labelLarge.tabular(), color = words.accent)
            Text(hero.series.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            WrappedCaption("${formatCount(hero.entriesRead)} ${plural(hero.entriesRead, words.entry)}")
        }
    }
}

@Composable
private fun WrappedChip(text: String, accent: Color) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(50)).background(accent.copy(alpha = CHIP_ALPHA)).padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("wrapped-genre"),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

private data class SeriesWords(
    val title: String,
    val entriesLabel: String,
    val seriesLabel: String,
    val entry: String,
    val accent: Color,
) {
    companion object {
        fun of(kind: SeriesKind): SeriesWords = when (kind) {
            SeriesKind.MANGA -> SeriesWords("Series · Manga & Manhwa", "Chapters read", "Series", "chapter", StatsPalette.Reading)
            SeriesKind.ANIME -> SeriesWords("Anime", "Episodes watched", "Shows", "episode", StatsPalette.Anime)
        }
    }
}

private const val COLLAGE_ASPECT = 3f / 4f
private const val SERIES_COVER_ASPECT = 2f / 3f
private const val CHIP_ALPHA = 0.22f
