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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.theoriacodex.app.series.rememberSeriesCoverRequest
import com.theoriacodex.app.source.SourceLogo
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.statistics.WrappedCodexHighlight
import com.theoriacodex.app.statistics.WrappedCreator
import com.theoriacodex.app.statistics.WrappedRevisitedPost
import com.theoriacodex.app.statistics.WrappedSeriesHighlight
import com.theoriacodex.app.statistics.WrappedSlide
import com.theoriacodex.app.statistics.WrappedSourceCount
import com.theoriacodex.app.statistics.WrappedSourceHighlight
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.series.SeriesKind

@Composable
internal fun WrappedTopCodexSlide(
    slide: WrappedSlide.TopCodex,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
) {
    val codices = listOf(slide.top) + slide.runnersUp
    var expandedId by rememberSaveable(slide.top.codexId) { mutableStateOf(slide.top.codexId) }
    val byTime = slide.top.watchingMs > 0L
    val max = (if (byTime) slide.top.watchingMs else slide.top.savedInYear.toLong()).coerceAtLeast(1L)
    WrappedSlideColumn {
        WrappedSlideTitle("Most-visited Codex")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            codices.forEachIndexed { index, codex ->
                WrappedCodexAccordionItem(
                    rank = index + 1,
                    codex = codex,
                    byTime = byTime,
                    max = max,
                    expanded = codex.codexId == expandedId,
                    environment = environment,
                    onExpand = { expandedId = codex.codexId },
                    onOpenPosts = onOpenPosts,
                    recoverPostMedia = recoverPostMedia,
                )
            }
        }
    }
}

@Composable
private fun WrappedCodexAccordionItem(
    rank: Int,
    codex: WrappedCodexHighlight,
    byTime: Boolean,
    max: Long,
    expanded: Boolean,
    environment: FeedCardEnvironment,
    onExpand: () -> Unit,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
) {
    val metric = codexMetricValue(codex, byTime)
    val container = if (expanded) MaterialTheme.colorScheme.surface else Color.Transparent
    val pad = if (expanded) 12.dp else 4.dp
    Column(
        Modifier.fillMaxWidth().clip(WrappedTileShape).background(container)
            .clickable(enabled = !expanded, role = Role.Tab, onClick = onExpand).padding(pad),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WrappedCodexAccordionHeader(rank, codex.name, codexMetricLabel(metric, byTime), metric.toFloat() / max, expanded)
        if (expanded) WrappedCodexExpandedBody(codex, environment, onOpenPosts, recoverPostMedia)
    }
}

@Composable
private fun WrappedCodexAccordionHeader(rank: Int, name: String, metricLabel: String, fraction: Float, expanded: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WrappedRank(rank)
            Text(
                name,
                Modifier.weight(1f),
                style = if (expanded) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            WrappedCaption(metricLabel)
        }
        WrappedMeter(fraction, StatsPalette.Codex)
    }
}

private fun codexMetricValue(codex: WrappedCodexHighlight, byTime: Boolean): Long =
    if (byTime) codex.watchingMs else codex.savedInYear.toLong()

@Composable
private fun codexMetricLabel(metric: Long, byTime: Boolean): String =
    if (byTime) formatStatsDuration(metric) else "${formatCount(metric)} added"

@Composable
private fun WrappedCodexExpandedBody(
    codex: WrappedCodexHighlight,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
) {
    val summary = codexSummary(codex)
    if (summary.isNotEmpty()) WrappedCaption(summary)
    val covers = codex.coverPosts.take(TOP_CODEX_COVERS)
    if (covers.isNotEmpty()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            covers.forEachIndexed { index, post ->
                WrappedLivePost(
                    post, environment,
                    wrappedOpenPostsAction(covers, index, onOpenPosts),
                    Modifier.weight(1f).aspectRatio(COLLAGE_ASPECT),
                    recoverPostMedia = recoverPostMedia,
                )
            }
            repeat(TOP_CODEX_COVERS - covers.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun codexSummary(codex: WrappedCodexHighlight): String = listOfNotNull(
    codex.watchingMs.takeIf { it > 0L }?.let { "${formatStatsDuration(it)} watched" },
    codex.opens.takeIf { it > 0L }?.let { "${formatCount(it)} ${plural(it, "open")}" },
    codex.savedInYear.takeIf { it > 0 }?.let { "${formatCount(it)} added" },
).joinToString(" · ")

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
internal fun WrappedMostRevisitedSlide(
    slide: WrappedSlide.MostRevisited,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
) {
    val featuredPosts = slide.posts.map(WrappedRevisitedPost::featured)
    val columns = if (slide.posts.size == 1) 1 else 2
    WrappedSlideColumn {
        WrappedSlideTitle("Most revisited")
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            slide.posts.withIndex().toList().chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { (index, revisited) ->
                        WrappedRevisitedCard(
                            rank = index + 1,
                            revisited = revisited,
                            environment = environment,
                            onOpen = wrappedOpenAction(featuredPosts, index, onOpenPosts),
                            recoverPostMedia = recoverPostMedia,
                            wide = columns == 1,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun WrappedRevisitedCard(
    rank: Int,
    revisited: WrappedRevisitedPost,
    environment: FeedCardEnvironment,
    onOpen: (() -> Unit)?,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    wide: Boolean,
    modifier: Modifier,
) {
    val featured = revisited.featured
    val source = wrappedPostId(featured)?.source?.displayName()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WrappedPostMedia(
            featured, environment, onOpen,
            Modifier.fillMaxWidth().aspectRatio(if (wide) REVISITED_WIDE_ASPECT else REVISITED_ASPECT),
            recoverPostMedia = recoverPostMedia,
        )
        Column(
            Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "#$rank  ${featured.label ?: source.orEmpty()}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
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

private enum class WrappedSourceTab(val label: String) { WATCHED("Watched"), SAVED("Saved") }

@Composable
internal fun WrappedSourcesSlide(
    slide: WrappedSlide.Sources,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
) {
    val defaultTab = if (slide.watchedSources.isNotEmpty()) WrappedSourceTab.WATCHED else WrappedSourceTab.SAVED
    var tab by rememberSaveable(defaultTab) { mutableStateOf(defaultTab) }
    val rows = if (tab == WrappedSourceTab.WATCHED) slide.watchedSources else slide.savedSources
    WrappedSlideColumn {
        WrappedSlideTitle("Top sources")
        if (slide.watchedSources.isNotEmpty() && slide.savedSources.isNotEmpty()) {
            StatsSegments(WrappedSourceTab.entries, tab, WrappedSourceTab::label) { tab = it }
        }
        WrappedSourceBars(rows, if (tab == WrappedSourceTab.WATCHED) StatsPalette.Watching else StatsPalette.Browsing)
        if (slide.topPostsBySource.isNotEmpty()) {
            WrappedSourceHighlightsGrid(slide.topPostsBySource, environment, onOpenPosts, recoverPostMedia)
        }
    }
}

@Composable
private fun WrappedSourceBars(rows: List<WrappedSourceCount>, accent: Color) {
    val max = rows.maxOfOrNull(WrappedSourceCount::count)?.coerceAtLeast(1L) ?: 1L
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SourceLogo(row.source, size = 18.dp)
                    Text(
                        row.source.displayName(),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    WrappedCaption("${row.percentage}% · ${formatCount(row.count)}")
                }
                WrappedMeter(row.count.toFloat() / max, accent)
            }
        }
    }
}

@Composable
private fun WrappedSourceHighlightsGrid(
    highlights: List<WrappedSourceHighlight>,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
) {
    val posts = highlights.map(WrappedSourceHighlight::topPost)
    val columns = if (highlights.size == 1) 1 else 2
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        highlights.withIndex().toList().chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (index, item) ->
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        WrappedPostMedia(
                            item.topPost, environment, wrappedOpenAction(posts, index, onOpenPosts),
                            Modifier.fillMaxWidth().aspectRatio(if (columns == 1) REVISITED_WIDE_ASPECT else 1f),
                            recoverPostMedia = recoverPostMedia,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            SourceLogo(item.source, size = 15.dp)
                            Text(
                                item.source.displayName(),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        WrappedCaption(sourceHighlightCaption(item))
                    }
                }
                if (row.size < columns) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun sourceHighlightCaption(item: WrappedSourceHighlight): String = listOfNotNull(
    item.watchedCount.takeIf { it > 0L }?.let { "${formatCount(it)} watched" },
    item.savedCount.takeIf { it > 0 }?.let { "${formatCount(it)} saved" },
).joinToString(" · ")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WrappedTagsSlide(
    slide: WrappedSlide.Tags,
    onOpenCreator: (CreatorProfile) -> Unit,
    canOpenCreator: (CreatorProfile) -> Boolean = { true },
) {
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
        slide.topCreator?.let { WrappedTopCreatorCard(it, onOpenCreator, canOpenCreator) }
        if (slide.quarters.isNotEmpty()) {
            WrappedSlideTitle("Top tag by season")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
                slide.quarters.forEach { quarter ->
                    WrappedNoteCard(
                        quarterMonthRange(quarter.quarter),
                        quarter.tag,
                        "${formatCount(quarter.postCount)} ${plural(quarter.postCount, "save")}",
                        Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun WrappedTopCreatorCard(
    creator: WrappedCreator,
    onOpenCreator: (CreatorProfile) -> Unit,
    canOpenCreator: (CreatorProfile) -> Boolean,
) {
    val openable = creator.profile?.takeIf(canOpenCreator)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(WrappedTileShape)
            .background(MaterialTheme.colorScheme.surface)
            .then(if (openable != null) Modifier.clickable(role = Role.Button) { onOpenCreator(openable) } else Modifier)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        creator.source?.let { SourceLogo(it, size = 22.dp) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Top saved creator", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(creator.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            WrappedCaption("${formatCount(creator.postCount)} ${plural(creator.postCount, "post")}")
        }
        if (openable != null) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal fun quarterMonthRange(quarter: Int): String = when (quarter) {
    1 -> "Jan–Mar"
    2 -> "Apr–Jun"
    3 -> "Jul–Sep"
    4 -> "Oct–Dec"
    else -> "Q$quarter"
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
    val maxEntries = slide.hero.entriesRead.coerceAtLeast(1)
    WrappedSlideColumn {
        WrappedSlideTitle(words.title, words.accent)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WrappedStatTile(formatCount(slide.entriesRead), words.entriesLabel, Modifier.weight(1f), words.accent)
            WrappedStatTile(formatCount(slide.seriesCount), words.seriesLabel, Modifier.weight(1f))
            seriesTimeTile(slide)?.let { (value, label) -> WrappedStatTile(value, label, Modifier.weight(1f)) }
        }
        WrappedSeriesHero(slide.hero, words)
        if (slide.runnersUp.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                slide.runnersUp.forEachIndexed { index, highlight ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            WrappedRank(index + 2)
                            Text(
                                highlight.series.title,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            WrappedCaption(formatCount(highlight.entriesRead))
                        }
                        WrappedMeter(highlight.entriesRead.toFloat() / maxEntries, words.accent)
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

private fun seriesTimeTile(slide: WrappedSlide.SeriesHistory): Pair<String, String>? {
    val tracked = slide.timeMs
    val estimated = slide.estimatedTimeMs
    return when {
        tracked != null -> formatStatsDuration(tracked) to "Time in Theoria"
        estimated != null -> "~${formatStatsDuration(estimated)}" to "Est. watch time"
        else -> null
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
private const val REVISITED_ASPECT = 3f / 4f
private const val REVISITED_WIDE_ASPECT = 4f / 3f
private const val SERIES_COVER_ASPECT = 2f / 3f
private const val CHIP_ALPHA = 0.22f
