package com.theoriacodex.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.statistics.WrappedBookends
import com.theoriacodex.app.statistics.WrappedCoverage
import com.theoriacodex.app.statistics.WrappedFeaturedPost
import com.theoriacodex.app.statistics.WrappedFormatShare
import com.theoriacodex.app.statistics.WrappedSlide
import com.theoriacodex.app.ui.components.FeedCardEnvironment
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DateTextStyle

@Composable
internal fun WrappedCoverSlide(slide: WrappedSlide.Cover) {
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize()) {
        if (slide.stillCoverPosts.isNotEmpty()) {
            Column(Modifier.fillMaxSize().alpha(COVER_MOSAIC_ALPHA), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                slide.stillCoverPosts.take(COVER_TILES).chunked(2).forEach { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        row.forEach { post -> WrappedStillImage(post, Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp)) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(0f to background, 0.3f to Color.Transparent, 0.55f to Color.Transparent, 0.85f to background),
                ),
            )
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(WrappedGutter),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
        ) {
            Text(
                "${slide.year}",
                style = MaterialTheme.typography.displayLarge.tabular(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text("Your year in Theoria", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(slide.profileName, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            coverSpan(slide.firstActiveDate, slide.lastActiveDate)?.let { WrappedCaption(it) }
            if (slide.savedPostCount > 0) {
                WrappedCaption("${formatCount(slide.savedPostCount)} ${plural(slide.savedPostCount, "post")} archived")
            }
        }
    }
}

private fun coverSpan(first: LocalDate?, last: LocalDate?): String? = when {
    first != null && last != null && first != last -> "${first.wrappedShortDate()} – ${last.wrappedShortDate()}"
    first != null -> first.wrappedShortDate()
    else -> last?.wrappedShortDate()
}

@Composable
internal fun WrappedTimeSlide(slide: WrappedSlide.Time) {
    val segments = listOf(
        TimeSegment("Watching", slide.activity.watchingMs, StatsPalette.Watching),
        TimeSegment("Browsing", slide.activity.browsingMs, StatsPalette.Browsing),
        TimeSegment("In Codices", slide.activity.codexMs, StatsPalette.Codex),
        TimeSegment("Reading", slide.activity.readingMs, StatsPalette.Reading),
        TimeSegment("Anime", slide.activity.animeMs, StatsPalette.Anime),
    ).filter { it.ms > 0L }
    val categorized = segments.sumOf(TimeSegment::ms)
    WrappedSlideColumn {
        WrappedSlideTitle("Time in Theoria")
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WrappedHero(formatStatsDuration(slide.activity.totalForegroundMs))
            if (slide.activity.appOpenCount > 0L) WrappedCaption("${formatCount(slide.activity.appOpenCount)} ${plural(slide.activity.appOpenCount, "open")}")
            coverageLabel(slide.coverage)?.let { WrappedCaption(it) }
        }
        WrappedSegmentedBar(segments.map { it.color to it.ms })
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            segments.forEach { segment ->
                WrappedLedgerRow(segment.color, segment.label, formatStatsDuration(segment.ms), percentOf(segment.ms, categorized))
            }
        }
        Column {
            WrappedHairlineRow("Posts watched", formatCount(slide.activity.watchedPostCount))
            WrappedHairlineRow("Searches run", formatCount(slide.activity.searchCount))
        }
    }
}

internal fun coverageLabel(coverage: WrappedCoverage): String? = when (coverage) {
    WrappedCoverage.FullYear -> null
    WrappedCoverage.PartialYear -> "Partial year"
    is WrappedCoverage.Since -> "Since ${coverage.date.format(DateTimeFormatter.ofPattern("MMMM d"))}"
}

@Composable
internal fun WrappedArchivingRhythmSlide(
    slide: WrappedSlide.ArchivingRhythm,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
) {
    var selectedMonth by rememberSaveable(slide.busiestMonth) { mutableStateOf(slide.busiestMonth) }
    val locale = LocalConfiguration.current.locales[0]
    WrappedSlideColumn {
        WrappedSlideTitle("Saving rhythm & archive")
        if (slide.savedPostCount > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WrappedStatTile(formatCount(slide.savedPostCount), "Saved", Modifier.weight(1f))
                WrappedStatTile(formatCount(slide.likedPostCount), "Liked, of saved", Modifier.weight(1f))
                WrappedStatTile(formatCount(slide.codicesCreated), "New Codices", Modifier.weight(1f))
            }
        }
        if (slide.monthlySaves.any { it > 0 }) {
            selectedMonth?.let { month ->
                val saves = slide.monthlySaves.getOrElse(month.value - 1) { 0 }
                val heading = if (month == slide.busiestMonth) {
                    "Busiest in ${month.getDisplayName(DateTextStyle.FULL, locale)}"
                } else {
                    month.getDisplayName(DateTextStyle.FULL, locale)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(heading, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
                    WrappedCaption("${formatCount(saves)} ${plural(saves, "save")}")
                }
            }
            WrappedMonthChart(slide.monthlySaves, slide.busiestMonth, selectedMonth) { selectedMonth = it }
        }
        Column {
            slide.busiestDay?.let { day ->
                WrappedHairlineRow("Busiest day", "${day.date.wrappedShortDate()} · ${formatCount(day.count)} ${plural(day.count, "save")}")
            }
            slide.longestStreak?.let { streak ->
                WrappedHairlineRow("Longest streak", "${formatCount(streak.days)} ${plural(streak.days, "day")}")
            }
        }
        if (slide.longestStreak != null && slide.streakFromPartialDailyHistory) {
            WrappedCaption("Daily history covers part of the year")
        }
        slide.bookends?.let { WrappedBookendsRow(it, environment, onOpenPosts, recoverPostMedia) }
    }
}

@Composable
private fun WrappedMonthChart(
    monthlySaves: List<Int>,
    peak: Month?,
    selectedMonth: Month?,
    onSelect: (Month) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val max = monthlySaves.maxOrNull()?.coerceAtLeast(1) ?: 1
    Row(Modifier.fillMaxWidth().height(MONTH_CHART_HEIGHT), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Month.entries.forEach { month ->
            val saves = monthlySaves.getOrElse(month.value - 1) { 0 }
            val isSelected = month == selectedMonth
            val barColor = when {
                isSelected -> MaterialTheme.colorScheme.primary
                month == peak -> MaterialTheme.colorScheme.primary.copy(alpha = PEAK_UNSELECTED_ALPHA)
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val labelColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .testTag("wrapped-month-${month.value}")
                    .semantics {
                        contentDescription = "${month.getDisplayName(DateTextStyle.FULL, locale)}: $saves ${plural(saves, "save")}"
                        selected = isSelected
                    }
                    .clickable(role = Role.Tab) { onSelect(month) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight((saves.toFloat() / max).coerceAtLeast(MIN_BAR_FRACTION))
                            .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)).background(barColor),
                    )
                }
                Text(
                    month.getDisplayName(DateTextStyle.NARROW, locale),
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = labelColor,
                )
            }
        }
    }
}

@Composable
private fun WrappedBookendsRow(
    bookends: WrappedBookends,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
) {
    val posts = listOf(bookends.first, bookends.latest)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        WrappedBookend(
            "First save", bookends.first, bookends.firstSavedOn, environment,
            wrappedOpenAction(posts, 0, onOpenPosts), recoverPostMedia, Modifier.weight(1f),
        )
        WrappedBookend(
            "Latest save", bookends.latest, bookends.latestSavedOn, environment,
            wrappedOpenAction(posts, 1, onOpenPosts), recoverPostMedia, Modifier.weight(1f),
        )
    }
}

@Composable
private fun WrappedBookend(
    label: String,
    featured: WrappedFeaturedPost,
    savedOn: LocalDate,
    environment: FeedCardEnvironment,
    onOpen: (() -> Unit)?,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WrappedPostMedia(
            featured, environment, onOpen,
            Modifier.fillMaxWidth().aspectRatio(BOOKEND_ASPECT),
            recoverPostMedia = recoverPostMedia,
        )
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        WrappedCaption(savedOn.wrappedShortDate())
    }
}

@Composable
internal fun WrappedMediaMixSlide(
    slide: WrappedSlide.MediaMix,
    environment: FeedCardEnvironment,
    onOpenPosts: (List<PostId>, Int) -> Unit,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)? = null,
) {
    val featuredPosts = slide.formats.map(WrappedFormatShare::topPost)
    WrappedSlideColumn {
        WrappedSlideTitle("Media mix")
        WrappedSegmentedBar(slide.formats.map { it.format.wrappedColor to it.count.toLong() })
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            slide.formats.forEach { share ->
                WrappedLedgerRow(share.format.wrappedColor, share.format.wrappedLabel, formatCount(share.count), share.percentage)
            }
            if (slide.totalGalleryPages > 0) {
                WrappedCaption("${formatCount(slide.totalGalleryPages)} gallery ${plural(slide.totalGalleryPages, "page")}")
            }
        }
        val columns = if (slide.formats.size == 1) 1 else 2
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            slide.formats.withIndex().toList().chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { (index, share) ->
                        WrappedFormatCard(
                            share, environment, wrappedOpenAction(featuredPosts, index, onOpenPosts),
                            recoverPostMedia, Modifier.weight(1f), columns == 1,
                        )
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun WrappedFormatCard(
    share: WrappedFormatShare,
    environment: FeedCardEnvironment,
    onOpen: (() -> Unit)?,
    recoverPostMedia: (suspend (Post, ImageRef) -> Post?)?,
    modifier: Modifier,
    wide: Boolean,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        WrappedPostMedia(
            share.topPost,
            environment,
            onOpen,
            Modifier.fillMaxWidth().aspectRatio(if (wide) WIDE_FORMAT_ASPECT else 1f).testTag("wrapped-format-${share.format.name}"),
            recoverPostMedia = recoverPostMedia,
        )
        Text(share.format.wrappedLabel, style = MaterialTheme.typography.labelLarge, color = share.format.wrappedColor)
        share.topPost.label?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val COVER_TILES = 6
private const val COVER_MOSAIC_ALPHA = 0.45f
private const val PEAK_UNSELECTED_ALPHA = 0.45f
private const val MIN_BAR_FRACTION = 0.02f
private const val BOOKEND_ASPECT = 3f / 4f
private const val WIDE_FORMAT_ASPECT = 4f / 3f
private val MONTH_CHART_HEIGHT = 128.dp
