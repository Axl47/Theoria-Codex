package com.theoriacodex.app.settings

import com.theoriacodex.app.ui.ScreenBackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import com.theoriacodex.app.ui.components.TheoriaAlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.statistics.WrappedRecap
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.app.media.stillPreview
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.statistics.CodexPostStatistic
import com.theoriacodex.app.statistics.CodexStatisticsSummary
import com.theoriacodex.app.statistics.SourceStatistic
import com.theoriacodex.app.statistics.StatisticsSummary
import com.theoriacodex.app.statistics.StatsShareOverall
import com.theoriacodex.app.statistics.shareOverall
import com.theoriacodex.app.statistics.TagStatistic
import com.theoriacodex.app.statistics.WrappedEntryPlacement
import com.theoriacodex.app.statistics.wrappedEntryPlacement
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.rememberFeedCardEnvironment
import com.theoriacodex.app.viewer.decodeViewerPostId
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.launch
import com.theoriacodex.app.ui.components.SettingsHeader
import androidx.compose.material.icons.Icons
import com.theoriacodex.data.repository.SettingDestinations
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Share
import com.theoriacodex.app.ui.components.SettingsGroup
import com.theoriacodex.app.ui.components.SettingsRowDivider
import com.theoriacodex.app.ui.components.SettingsRow
import com.theoriacodex.app.ui.components.SettingsPageColumn

internal data class TimeSegment(val label: String, val ms: Long, val color: Color)

private enum class PostSourceView(val label: String) { WATCHED("Watched"), SAVED("Saved") }
private enum class TagView(val label: String) { WATCHED("Watched"), SAVED("Saved") }
private enum class CodexPostView(val label: String) { OPENED("Opened"), VIDEOS("Videos"), IMAGES("Images") }

private class OpenRecap : ViewModel() {
    var recap by mutableStateOf<WrappedRecap?>(null)
        private set
    var page by mutableIntStateOf(0)

    fun open(opened: WrappedRecap) {
        page = 0
        recap = opened
    }

    fun close() {
        recap = null
    }
}

@Composable
fun StatsScreen(
    statistics: StatisticsSummary,
    onOpenPost: (PostId) -> Unit,
    onBack: () -> Unit,
    wrapped: StatsWrappedEntry = StatsWrappedEntry(),
    actions: StatsActions = StatsActions(),
    onShare: (year: Int?) -> Unit = {},
    onCompare: () -> Unit = {},
    today: LocalDate = LocalDate.now(),
) {
    val shown = viewModel { OpenRecap() }
    val open = shown.recap?.takeIf { it.profileId == statistics.profileId }
    var selectedCodexId by rememberSaveable(statistics.profileId) { mutableStateOf<String?>(null) }
    var comparingYear by rememberSaveable(statistics.profileId, open != null, open?.year) { mutableStateOf<Int?>(null) }
    var loadingWrapped by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val openYear: (Int) -> Unit = { year ->
        if (!loadingWrapped) {
            loadingWrapped = true
            scope.launch {
                try {
                    runCatchingPreservingCancellation { wrapped.loadRecap(year) }.getOrNull()?.let(shown::open)
                } finally {
                    loadingWrapped = false
                }
            }
        }
    }
    val selected = statistics.codices.firstOrNull { it.codexId == selectedCodexId }
    val entry = wrapped.state.takeIf { it.profileId == statistics.profileId } ?: WrappedStatsEntryState(profileId = statistics.profileId)
    when {
        open != null -> {
            val environment = rememberFeedCardEnvironment(
                actions.pixivUgoiraClient, emptyMap(), FeedDurations.NONE, resolvePostById = actions.resolveLivePost, showCardLike = false,
            )
            val openPosts = rememberPostsOpener(actions.openPosts)
            WrappedRecapScreen(
                open, environment, openPosts, actions.openCreator, { comparingYear = it }, actions.recoverPostMedia,
                canOpenCreator = actions.canOpenCreator, initialPage = shown.page,
                onPageChanged = { shown.page = it },
            ) {
                comparingYear = null
                shown.close()
            }
        }
        selected != null -> {
            ScreenBackHandler { selectedCodexId = null }
            CodexStatsDetail(selected, onOpenPost) { selectedCodexId = null }
        }
        else -> StatsOverview(statistics, onBack, wrappedEntryPlacement(today, entry.availableYears), entry, today, openYear, { onShare(null) }, onCompare) {
            selectedCodexId = it
        }
    }
    comparingYear?.takeIf { open != null && it == open.year }?.let { year ->
        CompareYearDialog(
            year,
            onShare = {
                comparingYear = null
                onShare(year)
            },
            onCompare = {
                comparingYear = null
                onCompare()
            },
            onDismiss = { comparingYear = null },
        )
    }
}

@Composable
private fun StatsFileActions(onShare: () -> Unit, onCompare: () -> Unit) {
    SettingsGroup(null) {
        SettingsRow(SettingDestinations.ShareStats.title, icon = Icons.Default.Share, onClick = onShare)
        SettingsRowDivider()
        SettingsRow(SettingDestinations.CompareStats.title, icon = Icons.AutoMirrored.Filled.CompareArrows, onClick = onCompare)
    }
}

@Composable
private fun CompareYearDialog(year: Int, onShare: () -> Unit, onCompare: () -> Unit, onDismiss: () -> Unit) {
    TheoriaAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Compare $year") },
        text = {
            Column {
                TextButton(onClick = onShare, modifier = Modifier.fillMaxWidth()) { Text("Share your $year file") }
                TextButton(onClick = onCompare, modifier = Modifier.fillMaxWidth()) { Text("Compare with a friend's file") }
            }
        },
        confirmButton = {},
    )
}

@Composable
fun rememberPostOpener(openPost: suspend (PostId) -> Unit): (PostId) -> Unit {
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    return { postId ->
        if (!opening) {
            opening = true
            scope.launch { try { openPost(postId) } finally { opening = false } }
        }
    }
}

@Composable
private fun rememberPostsOpener(openPosts: suspend (List<PostId>, Int) -> Unit): (List<PostId>, Int) -> Unit {
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    return { postIds, index ->
        if (!opening) {
            opening = true
            scope.launch { try { openPosts(postIds, index) } finally { opening = false } }
        }
    }
}

@Composable
private fun StatsOverview(
    statistics: StatisticsSummary,
    onBack: () -> Unit,
    placement: WrappedEntryPlacement,
    entry: WrappedStatsEntryState,
    today: LocalDate,
    onOpenYear: (Int) -> Unit,
    onShare: () -> Unit,
    onCompare: () -> Unit,
    onOpenCodex: (String) -> Unit,
) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val sections = listOf<Pair<String, @Composable () -> Unit>>(
        "Time" to { TimeSection(statistics, today) },
        "Posts" to { PostsSection(statistics) },
        "Searches" to { SearchesSection(statistics) },
        "Tags" to { TagsSection(statistics) },
        "Codices" to { CodicesSection(statistics.codices, onOpenCodex) },
    )
    val quietYears = when (placement) {
        is WrappedEntryPlacement.SeasonalTop -> placement.availableYears.filterNot { it == placement.featuredYear }
        is WrappedEntryPlacement.QuietBottom -> placement.availableYears
        WrappedEntryPlacement.Hidden -> emptyList()
    }
    val keys = buildList {
        add(HEADER_KEY)
        add(CHIPS_KEY)
        if (placement is WrappedEntryPlacement.SeasonalTop) add(SEASONAL_KEY)
        addAll(sections.map { it.first })
        if (quietYears.isNotEmpty()) add(QUIET_KEY)
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = list,
            modifier = Modifier.widthIn(max = 800.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = HEADER_KEY) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsHeader("Stats", onBack, SETTINGS_PATH)
                    StatsFileActions(onShare, onCompare)
                }
            }
            item(key = CHIPS_KEY) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(sections) { _, (label, _) ->
                        AssistChip(
                            onClick = { scope.launch { list.animateScrollToItem(keys.indexOf(label)) } },
                            label = { Text(label) },
                        )
                    }
                }
            }
            if (placement is WrappedEntryPlacement.SeasonalTop) {
                item(key = SEASONAL_KEY) {
                    val preview = entry.preview?.takeIf { it.year == placement.featuredYear }
                    SeasonalWrappedBannerCard(placement.featuredYear, preview?.subtitle.orEmpty(), preview?.coverPosts.orEmpty()) {
                        onOpenYear(placement.featuredYear)
                    }
                }
            }
            sections.forEach { (label, content) -> item(key = label) { Column { content() } } }
            if (quietYears.isNotEmpty()) {
                item(key = QUIET_KEY) { QuietWrappedRow(quietYears, onOpenYear) }
            }
        }
    }
}

private const val HEADER_KEY = "header"
private const val CHIPS_KEY = "chips"
private const val SEASONAL_KEY = "wrapped-seasonal"
private const val QUIET_KEY = "wrapped-quiet"

@Composable
private fun TimeSection(statistics: StatisticsSummary, today: LocalDate) {
    OverallTimeCard("All-time in Theoria", remember(statistics) { statistics.shareOverall() })
    Box(Modifier.padding(top = 8.dp)) { TrendCard(statistics, today) }
}

@Composable
internal fun OverallTimeCard(caption: String, overall: StatsShareOverall) {
    val categorized = overall.browsingMs + overall.watchingMs + overall.codexMs + overall.readingMs + overall.animeMs
    StatsCard {
        StatsCaption(caption)
        StatsHeadline(formatStatsDuration(overall.timeInAppMs))
        StatsCaption("across ${overall.appOpens} opens")
        TimeSplit(
            listOf(
                TimeSegment("Browsing", overall.browsingMs, StatsPalette.Browsing),
                TimeSegment("Watching", overall.watchingMs, StatsPalette.Watching),
                TimeSegment("In Codices", overall.codexMs, StatsPalette.Codex),
                TimeSegment("Reading", overall.readingMs, StatsPalette.Reading),
                TimeSegment("Anime", overall.animeMs, StatsPalette.Anime),
                TimeSegment("Other", (overall.timeInAppMs - categorized).coerceAtLeast(0L), StatsPalette.Other),
            ),
        )
    }
}

@Composable
private fun TrendCard(statistics: StatisticsSummary, today: LocalDate) {
    var range by rememberSaveable { mutableStateOf(StatsTrendRange.WEEK) }
    val bars = remember(statistics.history, range, today) { statsTrendBars(statistics.history, today, range) }
    val totalMs = bars.sumOf(StatsTrendBar::foregroundMs)
    val watched = bars.sumOf(StatsTrendBar::watchedPosts)
    StatsCard {
        StatsSegments(StatsTrendRange.entries, range, { it.label }) { range = it }
        if (statistics.history.isEmpty()) {
            StatsCaption("Your trends start today. Activity appears here day by day.")
            return@StatsCard
        }
        Text(formatStatsDuration(totalMs), style = MaterialTheme.typography.titleLarge)
        StatsCaption("in app · $watched posts watched")
        TrendBars(bars, range.label)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatsCaption(bars.first().label)
            StatsCaption(bars.last().label)
        }
    }
}

@Composable
private fun TrendBars(bars: List<StatsTrendBar>, rangeLabel: String) {
    val barColor = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val peak = bars.maxOf(StatsTrendBar::foregroundMs).coerceAtLeast(1L)
    val description = "Time in app over $rangeLabel: " + bars.joinToString { bar ->
        "${bar.label} ${formatStatsDuration(bar.foregroundMs)}"
    }
    Canvas(Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = description }) {
        val gap = 2.dp.toPx()
        val width = (size.width - gap * (bars.size - 1)) / bars.size
        val minimum = 2.dp.toPx()
        bars.forEachIndexed { index, bar ->
            val value = bar.foregroundMs
            val height = if (value <= 0L) minimum else (size.height * value / peak).coerceAtLeast(minimum)
            drawRoundRect(
                color = if (value <= 0L) track else barColor,
                topLeft = Offset(index * (width + gap), size.height - height),
                size = Size(width, height),
                cornerRadius = CornerRadius(minOf(4.dp.toPx(), width / 2)),
            )
        }
    }
}

@Composable
private fun PostsSection(statistics: StatisticsSummary) {
    var view by rememberSaveable { mutableStateOf(PostSourceView.WATCHED) }
    StatsSectionTitle("Posts")
    StatTiles(
        "Watched" to statistics.activity.watchedPostCount,
        "Saved" to statistics.savedPostCount,
        "Saved from For You" to statistics.forYouSaveCount,
        "Links copied" to statistics.postUrlCopyCount,
    )
    Box(Modifier.padding(top = 8.dp)) {
        StatsCard {
            StatsSegments(PostSourceView.entries, view, { it.label }) { view = it }
            SourceBars(if (view == PostSourceView.WATCHED) statistics.watchedSources else statistics.savedSources)
        }
    }
}

@Composable
private fun SearchesSection(statistics: StatisticsSummary) {
    StatsSectionTitle("Searches")
    StatTiles("Searches" to statistics.activity.searchCount)
    Box(Modifier.padding(top = 8.dp)) {
        StatsCard { SourceBars(statistics.searchSources) }
    }
}

@Composable
private fun TagsSection(statistics: StatisticsSummary) {
    var view by rememberSaveable { mutableStateOf(TagView.WATCHED) }
    val rows: List<TagStatistic> = if (view == TagView.WATCHED) statistics.topWatchedTags else statistics.topSavedTags
    StatsSectionTitle("Top tags")
    StatsCard {
        StatsSegments(TagView.entries, view, { it.label }) { view = it }
        if (rows.isEmpty()) StatsCaption("No tags yet.")
        rows.forEach { row ->
            StatBar("${row.key.tag} · ${row.key.source.displayName()}", "${row.percentage}% · ${row.count}", row.percentage)
        }
    }
}

@Composable
private fun CodicesSection(codices: List<CodexStatisticsSummary>, onOpen: (String) -> Unit) {
    StatsSectionTitle("Codices")
    if (codices.isEmpty()) {
        StatsCaption("No Codices yet.")
        return
    }
    SettingsGroup(null) {
        codices.forEachIndexed { index, codex ->
            if (index > 0) SettingsRowDivider()
            SettingsRow(
                codex.name,
                "${codex.entries} opens · ${formatStatsDuration(codex.watchingMs)} watched",
                onClick = { onOpen(codex.codexId) },
            )
        }
    }
}

@Composable
private fun CodexStatsDetail(codex: CodexStatisticsSummary, onOpenPost: (PostId) -> Unit, onBack: () -> Unit) {
    var view by rememberSaveable(codex.codexId) { mutableStateOf(CodexPostView.OPENED) }
    SettingsPageColumn {
        SettingsHeader(codex.name, onBack, SETTINGS_PATH + "Stats")
        StatsCard {
            StatsCaption("Time inside")
            StatsHeadline(formatStatsDuration(codex.browsingMs + codex.watchingMs))
            TimeSplit(
                listOf(
                    TimeSegment("Browsing", codex.browsingMs, StatsPalette.Browsing),
                    TimeSegment("Watching", codex.watchingMs, StatsPalette.Watching),
                ),
            )
        }
        StatTiles("Times opened" to codex.entries, "Post opens" to codex.postsSeen)
        StatsSectionTitle("Top posts")
        StatsCard {
            StatsSegments(CodexPostView.entries, view, { it.label }) { view = it }
            val rows = when (view) {
                CodexPostView.OPENED -> codex.topOpened
                CodexPostView.VIDEOS -> codex.topVideos
                CodexPostView.IMAGES -> codex.topImages
            }
            if (rows.isEmpty()) StatsCaption("No activity yet.")
            rows.forEach { row -> TopPostRow(row, duration = view != CodexPostView.OPENED, onOpenPost) }
        }
    }
}

@Composable
private fun TopPostRow(row: CodexPostStatistic, duration: Boolean, onOpen: (PostId) -> Unit) {
    val amount = if (duration) formatStatsDuration(row.value) else row.value.toString()
    StatsPostRow(row.key, row.label, "${row.percentage}% · $amount", row.percentage, row.thumbnail?.let(::File), onOpen = onOpen)
}

@Composable
internal fun StatsPostRow(
    postKey: String,
    label: String,
    value: String,
    percentage: Int,
    thumbnail: Any?,
    reserveThumbnail: Boolean = false,
    onOpen: (PostId) -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val postId = remember(postKey) { decodeViewerPostId(postKey) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).sizeIn(minHeight = 48.dp).clip(RoundedCornerShape(10.dp))
                .clickable(enabled = postId != null, role = Role.Button, onClickLabel = "Open post") { postId?.let(onOpen) },
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (thumbnail != null || reserveThumbnail) StatsPostThumbnail(postKey, thumbnail)
            Box(Modifier.weight(1f)) { StatBar(label, value, percentage) }
        }
        trailing()
    }
}

@Composable
internal fun StatsPostThumbnail(postKey: String, thumbnail: Any?) {
    AsyncImage(
        model = thumbnail, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (thumbnail != null) Modifier.testTag("stats-post-thumbnail:$postKey") else Modifier),
    )
}

@Composable
internal fun rememberStatsPostThumbnail(key: String, retainedPath: String?, loadPost: suspend (PostId) -> Post?): Any? {
    val context = LocalContext.current
    val loaded by produceState<Post?>(null, key, retainedPath) {
        if (retainedPath == null) value = decodeViewerPostId(key)?.let { loadPost(it) }
    }
    return remember(retainedPath, loaded, context) {
        retainedPath?.let(::File) ?: loaded?.let { post ->
            val still = post.stillPreview
            still.localPath?.let(::File) ?: still.url?.let {
                MediaRequestFactory.imageRequest(context, it, post.id.source, crossfade = false, staticAnimatedWebPFrame = true)
            }
        }
    }
}

@Composable
private fun SourceBars(rows: List<SourceStatistic>) {
    if (rows.isEmpty()) StatsCaption("No activity yet.")
    rows.forEach { row -> StatBar(row.source.displayName(), "${row.percentage}% · ${row.count}", row.percentage) }
}

@Composable
private fun StatBar(label: String, value: String, percentage: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            StatsCaption(value)
        }
        LinearProgressIndicator(
            progress = { percentage.coerceIn(0, 100) / 100f },
            modifier = Modifier.fillMaxWidth().height(6.dp),
            drawStopIndicator = {},
        )
    }
}

@Composable
internal fun TimeSplit(segments: List<TimeSegment>) {
    val visible = segments.filter { it.ms > 0L }
    if (visible.isEmpty()) return
    Row(Modifier.fillMaxWidth().height(12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        visible.forEach { segment ->
            Box(
                Modifier.weight(segment.ms.toFloat()).fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp)).background(segment.color),
            )
        }
    }
    visible.forEach { segment ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(segment.color))
            Text(segment.label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(formatStatsDuration(segment.ms), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun StatTiles(vararg tiles: Pair<String, Long>) {
    val locale = LocalConfiguration.current.locales[0]
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.toList().chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (label, value) ->
                    Card(Modifier.weight(1f), shape = RoundedCornerShape(16.dp)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("%,d".format(locale, value), style = MaterialTheme.typography.titleLarge)
                            StatsCaption(label)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> StatsSegments(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {},
                label = { Text(label(option)) },
            )
        }
    }
}

@Composable
internal fun StatsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
internal fun StatsHeadline(text: String) {
    Text(text, style = MaterialTheme.typography.displaySmall)
}

@Composable
internal fun StatsSectionTitle(text: String) {
    Text(
        text,
        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun StatsCaption(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
