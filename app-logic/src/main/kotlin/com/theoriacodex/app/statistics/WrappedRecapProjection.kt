package com.theoriacodex.app.statistics

import com.theoriacodex.app.media.PostFormat
import com.theoriacodex.app.media.postFormat
import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.data.repository.DailyActivity
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.SeriesYearActivity
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import kotlin.math.roundToInt

object WrappedRecapProjection {
    fun build(
        profileId: String,
        profileName: String,
        isPrimaryProfile: Boolean,
        year: Int,
        statistics: LifetimeStatistics,
        firstDatedActivity: LocalDate?,
        hasUndatedLegacyActivity: Boolean,
        codices: List<Codex>,
        codexItems: List<CodexItem>,
        postsById: Map<PostId, Post>,
        likesInYear: List<LikedPost>,
        seriesActivityInYear: List<SeriesYearActivity>,
        lifetimeTagAffinity: TagAffinityInputs,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): WrappedRecap {
        val library = YearLibrary.of(year, zoneId, codices, codexItems, likesInYear, postsById, statistics)
        val series = listOfNotNull(
            seriesSlide(SeriesKind.MANGA, seriesActivityInYear, statistics.readingMs, isPrimaryProfile),
            seriesSlide(SeriesKind.ANIME, seriesActivityInYear, statistics.animeMs, isPrimaryProfile),
        )
        val shownKinds = series.mapTo(HashSet()) { it.kind }
        val readDates = seriesActivityInYear.filter { it.series.series.id.source.seriesKind in shownKinds }
            .flatMap { it.readEntriesInYear.mapNotNull { entry -> entry.lastReadAtEpochMs?.let(library::date) } }
        val time = timeSlide(statistics, year, firstDatedActivity, hasUndatedLegacyActivity)
        val archivingRhythm = archivingRhythmSlide(library, codices, statistics, hasUndatedLegacyActivity)
        val topCodex = topCodexSlide(library, codices, statistics)
        val sources = sourcesSlide(library, statistics)
        val tags = wrappedTagsSlide(library, lifetimeTagAffinity)
        val body = listOfNotNull(
            time,
            archivingRhythm,
            mediaMixSlide(library),
            topCodex,
            mostRevisitedSlide(library),
            sources,
            tags,
        ) + series
        val cover = coverSlide(library, profileName, statistics, readDates).takeIf { body.isNotEmpty() }
        val summary = summarySlide(library, profileName, statistics, series, topCodex, tags)
        return WrappedRecap(profileId, profileName, year, listOfNotNull(cover) + body + summary)
    }
}

fun wrappedEntryPlacement(today: LocalDate, availableYears: List<Int>): WrappedEntryPlacement {
    if (availableYears.isEmpty()) return WrappedEntryPlacement.Hidden
    val featured = when (today.month) {
        Month.DECEMBER -> today.year
        Month.JANUARY -> today.year - 1
        else -> null
    }
    return if (featured != null && featured in availableYears) {
        WrappedEntryPlacement.SeasonalTop(featured, availableYears)
    } else {
        WrappedEntryPlacement.QuietBottom(availableYears)
    }
}

fun wrappedAvailableYears(
    statsYears: Collection<Int>,
    saveTimestamps: Collection<Long>,
    likeTimestamps: Collection<Long>,
    seriesReadTimestamps: Collection<Long>,
    includeSeriesYears: Boolean,
    zoneId: ZoneId,
): List<Int> {
    val activity = saveTimestamps.asSequence() + likeTimestamps + if (includeSeriesYears) seriesReadTimestamps.asSequence() else emptySequence()
    return (statsYears.asSequence() + activity.map { localDate(it, zoneId).year }).toSortedSet(reverseOrder()).toList()
}

data class WrappedSavedHighlights(
    val peakMonth: Month?,
    val topTags: List<String>,
    val topCreator: String?,
    val topSource: SourceKey?,
)

fun wrappedSavedHighlights(
    year: Int,
    codexItems: List<CodexItem>,
    postsById: Map<PostId, Post>,
    zoneId: ZoneId = ZoneId.systemDefault(),
): WrappedSavedHighlights {
    val library = YearLibrary.fromItems(year, zoneId, codexItems, emptyList(), postsById, LifetimeStatistics())
    val posts = library.rankedSavedPosts.mapNotNull(library.postsById::get)
    return WrappedSavedHighlights(
        peakMonth = busiestMonth(monthlySaves(organicSaveDates(library))),
        topTags = wrappedTopTags(posts, TagAffinityInputs.Empty).take(SUMMARY_TAGS).map(WrappedTag::tag),
        topCreator = wrappedTopCreator(posts)?.name,
        topSource = topSavedSource(library),
    )
}

internal class YearLibrary(
    val year: Int,
    val zoneId: ZoneId,
    val savedAt: Map<PostId, Long>,
    val latestSavedAt: Map<PostId, Long>,
    val likedIds: Set<PostId>,
    val itemsByCodex: Map<String, List<CodexItem>>,
    val postsById: Map<PostId, Post>,
    val thumbnails: Map<String, String>,
    val postStatistics: Map<String, MergedPostStatistics>,
) {
    private val codexCounts: Map<PostId, Int> =
        itemsByCodex.values.flatMap { items -> items.map(CodexItem::postId).distinct() }.groupingBy { it }.eachCount()

    val postsByKey: Map<String, Post> by lazy { postsById.values.associateBy { statisticsPostKey(it.id) } }

    val rankedSavedPosts: List<PostId> by lazy { savedAt.keys.sortedWith(postRanking) }

    val savesInOrder: List<Map.Entry<PostId, Long>> by lazy {
        savedAt.entries.sortedWith(compareBy<Map.Entry<PostId, Long>> { it.value }.thenBy { statisticsPostKey(it.key) })
    }

    val bulkImported: Set<PostId> by lazy { bulkImported(savesInOrder) }

    val postRanking: Comparator<PostId> = compareByDescending<PostId> { postStatistics[statisticsPostKey(it)]?.opens ?: 0L }
        .thenByDescending { postStatistics[statisticsPostKey(it)]?.viewingMs ?: 0L }
        .thenByDescending { codexCounts[it] ?: 0 }
        .thenByDescending { latestSavedAt[it] ?: 0L }
        .thenBy { statisticsPostKey(it) }

    fun date(epochMs: Long): LocalDate = localDate(epochMs, zoneId)

    fun featured(id: PostId): WrappedFeaturedPost = featured(statisticsPostKey(id), postsById[id])

    fun featured(key: String, post: Post?): WrappedFeaturedPost =
        WrappedFeaturedPost(key, post, thumbnails[key], postStatistics[key]?.label ?: post?.title?.takeIf(String::isNotBlank))

    companion object {
        fun of(
            year: Int,
            zoneId: ZoneId,
            codices: List<Codex>,
            codexItems: List<CodexItem>,
            likes: List<LikedPost>,
            postsById: Map<PostId, Post>,
            statistics: LifetimeStatistics,
        ): YearLibrary {
            val codexIds = codices.mapTo(HashSet(), Codex::codexId)
            return fromItems(year, zoneId, codexItems.filter { it.codexId in codexIds }, likes, postsById, statistics)
        }

        fun fromItems(
            year: Int,
            zoneId: ZoneId,
            items: List<CodexItem>,
            likes: List<LikedPost>,
            postsById: Map<PostId, Post>,
            statistics: LifetimeStatistics,
        ): YearLibrary {
            val saves = items.map { it.postId to it.savedAtEpochMs } + likes.map { it.postId to it.likedAtEpochMs }
            val inYear = saves.filter { (_, at) -> localDate(at, zoneId).year == year }.groupBy({ it.first }, { it.second })
            return YearLibrary(
                year,
                zoneId,
                savedAt = inYear.mapValues { (_, times) -> times.min() },
                latestSavedAt = inYear.mapValues { (_, times) -> times.max() },
                likedIds = likes.filter { localDate(it.likedAtEpochMs, zoneId).year == year }.mapTo(HashSet(), LikedPost::postId),
                itemsByCodex = items.groupBy(CodexItem::codexId),
                postsById = postsById,
                thumbnails = statistics.thumbnails,
                postStatistics = mergedPostStatistics(statistics),
            )
        }
    }
}

internal data class MergedPostStatistics(val opens: Long, val viewingMs: Long, val label: String?)

private fun mergedPostStatistics(statistics: LifetimeStatistics): Map<String, MergedPostStatistics> =
    statistics.codexStatistics.values
        .flatMap { it.posts.entries }
        .groupBy({ it.key }, { it.value })
        .mapValues { (_, rows) ->
            MergedPostStatistics(
                opens = rows.sumOf { it.opens },
                viewingMs = rows.sumOf { it.videoMs + it.imageMs },
                label = rows.map { it.label }.firstOrNull(String::isNotBlank),
            )
        }

private fun coverSlide(
    library: YearLibrary,
    profileName: String,
    statistics: LifetimeStatistics,
    readDates: List<LocalDate>,
): WrappedSlide.Cover {
    val activeDates = library.savedAt.values.map(library::date) + activeHistoryDays(statistics, library.year) + readDates
    val stills = library.rankedSavedPosts.mapNotNull(library.postsById::get).filter { postFormat(it) == PostFormat.STILL }
    return WrappedSlide.Cover(
        year = library.year,
        profileName = profileName,
        stillCoverPosts = stills.take(COVER_POSTS),
        firstActiveDate = activeDates.minOrNull(),
        lastActiveDate = activeDates.maxOrNull(),
        savedPostCount = library.savedAt.size,
    )
}

private fun timeSlide(
    statistics: LifetimeStatistics,
    year: Int,
    firstDatedActivity: LocalDate?,
    hasUndatedLegacyActivity: Boolean,
): WrappedSlide.Time? {
    if (statistics.totalForegroundMs <= 0L) return null
    val coverage = when {
        hasUndatedLegacyActivity -> WrappedCoverage.PartialYear
        firstDatedActivity != null && firstDatedActivity.isAfter(LocalDate.of(year, 1, COVERAGE_GRACE_DAY)) ->
            WrappedCoverage.Since(firstDatedActivity)
        else -> WrappedCoverage.FullYear
    }
    return WrappedSlide.Time(
        statistics.totalForegroundMs, statistics.appOpenCount, statistics.browsingMs, statistics.watchingMs, statistics.codexMs,
        statistics.readingMs, statistics.animeMs, statistics.watchedPostCount, statistics.searchCount, coverage,
    )
}

private fun archivingRhythmSlide(
    library: YearLibrary,
    codices: List<Codex>,
    statistics: LifetimeStatistics,
    hasUndatedLegacyActivity: Boolean,
): WrappedSlide.ArchivingRhythm? {
    val saveDates = organicSaveDates(library)
    val streak = longestStreak(activeHistoryDays(statistics, library.year))?.takeIf { it.days >= MIN_STREAK_DAYS }
    if (library.savedAt.isEmpty() && streak == null) return null
    val monthly = monthlySaves(saveDates)
    val busiestDay = saveDates.groupingBy { it }.eachCount().entries.sortedBy { it.key }.maxByOrNull { it.value }
    val historyStart = statistics.history.keys.filter { it.year == library.year }.minOrNull()
    val partial = hasUndatedLegacyActivity || historyStart == null ||
        historyStart.isAfter(LocalDate.of(library.year, 1, COVERAGE_GRACE_DAY))
    val created = codices.count { codex ->
        !codex.codexId.startsWith(ProfileLibraryIds.LIKES_PREFIX) && library.date(codex.createdAtEpochMs).year == library.year
    }
    return WrappedSlide.ArchivingRhythm(
        savedPostCount = library.savedAt.size,
        likedPostCount = library.likedIds.size,
        codicesCreated = created,
        bookends = bookends(library),
        monthlySaves = monthly,
        busiestMonth = busiestMonth(monthly),
        busiestDay = busiestDay?.let { WrappedDayCount(it.key, it.value) },
        longestStreak = streak,
        streakFromPartialDailyHistory = streak != null && partial,
    )
}

private fun organicSaveDates(library: YearLibrary): List<LocalDate> =
    library.savedAt.filterKeys { it !in library.bulkImported }.values.map(library::date)

private fun monthlySaves(saveDates: List<LocalDate>): List<Int> =
    List(Month.entries.size) { month -> saveDates.count { it.monthValue == month + 1 } }

private fun busiestMonth(monthly: List<Int>): Month? =
    monthly.indices.maxByOrNull { monthly[it] }?.takeIf { monthly[it] > 0 }?.let { Month.of(it + 1) }

private fun bookends(library: YearLibrary): WrappedBookends? {
    if (library.savesInOrder.size < 2) return null
    val first = library.savesInOrder.firstOrNull { it.key !in library.bulkImported } ?: return null
    val latest = library.latestSavedAt.entries
        .sortedWith(compareByDescending<Map.Entry<PostId, Long>> { it.value }.thenBy { statisticsPostKey(it.key) }).first()
    if (first.key == latest.key) return null
    return WrappedBookends(library.featured(first.key), library.date(first.value), library.featured(latest.key), library.date(latest.value))
}

private fun bulkImported(savesInOrder: List<Map.Entry<PostId, Long>>): Set<PostId> {
    val bulk = HashSet<PostId>()
    var end = 0
    var lastMarked = -1
    for (start in savesInOrder.indices) {
        if (end < start) end = start
        while (end + 1 < savesInOrder.size && savesInOrder[end + 1].value - savesInOrder[start].value <= BULK_WINDOW_MS) end++
        if (end - start + 1 >= BULK_IMPORT_MIN_ITEMS) {
            (maxOf(start, lastMarked + 1)..end).mapTo(bulk) { savesInOrder[it].key }
            lastMarked = end
        }
    }
    return bulk
}

private fun mediaMixSlide(library: YearLibrary): WrappedSlide.MediaMix? {
    val byFormat = library.rankedSavedPosts.mapNotNull(library.postsById::get).groupBy(::postFormat)
    val total = byFormat.values.sumOf { it.size }
    if (total == 0) return null
    val formats = PostFormat.entries.mapNotNull { format ->
        val posts = byFormat[format] ?: return@mapNotNull null
        WrappedFormatShare(format, posts.size, percentageOf(posts.size, total), library.featured(posts.first().id))
    }
    val pages = byFormat[PostFormat.GALLERY].orEmpty().sumOf { it.mediaCount ?: it.media.size }
    return WrappedSlide.MediaMix(formats, pages)
}

private fun topCodexSlide(library: YearLibrary, codices: List<Codex>, statistics: LifetimeStatistics): WrappedSlide.TopCodex? {
    val liveIds = codices.mapTo(HashSet(), Codex::codexId)
    val live = codices.filter { isCuratedCodex(it.codexId) }.map { it.codexId to it.name }
    val deleted = (statistics.codexStatistics.keys + statistics.codexEntryCounts.keys)
        .filter { codexId -> codexId !in liveIds && isCuratedCodex(codexId) }
        .map { codexId -> codexId to (statistics.codexStatistics[codexId]?.name?.takeIf(String::isNotBlank) ?: DELETED_CODEX_NAME) }
    val ranked = (live + deleted)
        .map { (codexId, name) -> codexHighlight(library, codexId, name, statistics) }
        .filter { it.watchingMs > 0L || it.opens > 0L || it.entries > 0L || it.savedInYear > 0 }
        .sortedWith(
            compareByDescending<WrappedCodexHighlight> { it.watchingMs }.thenByDescending { it.entries }.thenByDescending { it.savedInYear }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.codexId },
        )
    val top = ranked.firstOrNull() ?: return null
    return WrappedSlide.TopCodex(top, ranked.drop(1).take(CODEX_RUNNERS_UP))
}

private fun isCuratedCodex(codexId: String): Boolean =
    !codexId.startsWith(ProfileLibraryIds.LIKES_PREFIX) && !codexId.startsWith(ProfileLibraryIds.VIRTUAL_CODEX_PREFIX)

private fun codexHighlight(library: YearLibrary, codexId: String, name: String, statistics: LifetimeStatistics): WrappedCodexHighlight {
    val opens = statistics.codexStatistics[codexId]?.posts.orEmpty()
    val items = library.itemsByCodex[codexId].orEmpty()
    val savedCover = items.sortedWith(
        compareByDescending<CodexItem> { opens[statisticsPostKey(it.postId)]?.opens ?: 0L }.thenByDescending { it.savedAtEpochMs },
    ).mapNotNull { library.postsById[it.postId] }
    val openedCover = opens.entries.sortedWith(compareByDescending<Map.Entry<String, CodexPostStatistics>> { it.value.opens }.thenBy { it.key })
        .mapNotNull { library.postsByKey[it.key] }
    return WrappedCodexHighlight(
        codexId = codexId,
        name = name,
        watchingMs = statistics.codexStatistics[codexId]?.watchingMs ?: 0L,
        opens = opens.values.sumOf { it.opens },
        entries = statistics.codexEntryCounts[codexId] ?: 0L,
        savedInYear = items.filter { library.date(it.savedAtEpochMs).year == library.year }.distinctBy(CodexItem::postId).size,
        coverPosts = (savedCover + openedCover).distinctBy(Post::id).take(CODEX_COVER_POSTS),
    )
}

private fun mostRevisitedSlide(library: YearLibrary): WrappedSlide.MostRevisited? {
    val posts = library.postStatistics.entries
        .filter { (_, stats) -> stats.opens > 0L || stats.viewingMs > 0L }
        .sortedWith(
            compareByDescending<Map.Entry<String, MergedPostStatistics>> { it.value.opens }.thenByDescending { it.value.viewingMs }
                .thenBy { it.key },
        )
        .take(REVISITED_POSTS)
        .map { (key, stats) -> WrappedRevisitedPost(library.featured(key, library.postsByKey[key]), stats.opens, stats.viewingMs) }
    return posts.takeIf { it.isNotEmpty() }?.let(WrappedSlide::MostRevisited)
}

private fun sourcesSlide(library: YearLibrary, statistics: LifetimeStatistics): WrappedSlide.Sources? {
    val savedBySource = library.savedAt.keys.groupingBy(PostId::source).eachCount()
    val watchedRows = rankedSourceCounts(statistics.watchedBySource)
    val savedRows = rankedSourceCounts(savedBySource.mapValues { it.value.toLong() })
    if (watchedRows.isEmpty() && savedRows.isEmpty()) return null
    val topPostsBySource = library.rankedSavedPosts
        .groupBy(PostId::source)
        .entries
        .sortedWith(
            compareByDescending<Map.Entry<SourceKey, List<PostId>>> {
                saturatingAdd((statistics.watchedBySource[it.key] ?: 0L).coerceAtLeast(0L), it.value.size.toLong())
            }
                .thenByDescending { it.value.size }
                .thenBy { it.key.id },
        )
        .take(SOURCE_HIGHLIGHT_POSTS)
        .map { (source, ids) ->
            WrappedSourceHighlight(
                source = source,
                topPost = library.featured(ids.first()),
                savedCount = savedBySource[source] ?: ids.size,
                watchedCount = statistics.watchedBySource[source] ?: 0L,
            )
        }
    return WrappedSlide.Sources(watchedRows, savedRows, topPostsBySource)
}

private fun rankedSourceCounts(counts: Map<SourceKey, Long>): List<WrappedSourceCount> {
    val positive = counts.filterValues { it > 0L }
    val total = positive.values.sumOf(Long::toDouble)
    if (total <= 0.0) return emptyList()
    return positive.entries
        .sortedWith(compareByDescending<Map.Entry<SourceKey, Long>> { it.value }.thenBy { it.key.id })
        .take(TOP_SOURCES)
        .map { (source, count) -> WrappedSourceCount(source, count, ((count.toDouble() * 100.0) / total).roundToInt()) }
}

private fun seriesSlide(
    kind: SeriesKind,
    activity: List<SeriesYearActivity>,
    timeMs: Long,
    isPrimaryProfile: Boolean,
): WrappedSlide.SeriesHistory? {
    val ofKind = activity.filter { it.series.series.id.source.seriesKind == kind && it.readEntriesInYear.isNotEmpty() }
    val entriesRead = ofKind.sumOf { it.readEntriesInYear.size }
    if (!(isPrimaryProfile || timeMs > 0L) || entriesRead == 0) return null
    val ranked = ofKind.sortedWith(
        compareByDescending<SeriesYearActivity> { it.readEntriesInYear.size }
            .thenByDescending { it.readEntriesInYear.maxOf { entry -> entry.lastReadAtEpochMs ?: 0L } }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.series.series.title }
            .thenBy { it.series.series.id.address },
    ).map { WrappedSeriesHighlight(it.series.series, it.readEntriesInYear.size) }
    val genres = ofKind.flatMap { it.series.series.genres.map(String::trim).filter(String::isNotBlank).distinctBy(String::lowercase) }
        .groupBy(String::lowercase)
        .entries.sortedWith(compareByDescending<Map.Entry<String, List<String>>> { it.value.size }.thenBy { it.key })
        .take(SERIES_GENRES).map { it.value.first() }
    val estimatedTimeMs = if (kind == SeriesKind.ANIME) {
        ofKind.asSequence()
            .flatMap { it.readEntriesInYear.asSequence() }
            .mapNotNull { entry -> entry.length?.takeIf { ms -> ms in 1L..MAX_ANIME_EPISODE_MS } }
            .fold(0L, ::saturatingAdd)
            .takeIf { it > 0L }
    } else {
        null
    }
    return WrappedSlide.SeriesHistory(
        kind = kind,
        entriesRead = entriesRead,
        seriesCount = ofKind.size,
        hero = ranked.first(),
        runnersUp = ranked.drop(1).take(SERIES_RUNNERS_UP),
        topGenres = genres,
        timeMs = timeMs.takeIf { it > 0L },
        estimatedTimeMs = estimatedTimeMs,
        sharedAcrossProfiles = !isPrimaryProfile,
    )
}

private fun summarySlide(
    library: YearLibrary,
    profileName: String,
    statistics: LifetimeStatistics,
    series: List<WrappedSlide.SeriesHistory>,
    topCodex: WrappedSlide.TopCodex?,
    tags: WrappedSlide.Tags?,
): WrappedSlide.Summary {
    val stills = library.rankedSavedPosts.mapNotNull(library.postsById::get).filter { postFormat(it) == PostFormat.STILL }
    return WrappedSlide.Summary(
        year = library.year,
        profileName = profileName,
        artPosts = stills.take(SUMMARY_ART_POSTS),
        savedPostCount = library.savedAt.size,
        likedPostCount = library.likedIds.size,
        totalForegroundMs = statistics.totalForegroundMs,
        watchedPostCount = statistics.watchedPostCount,
        chaptersRead = series.filter { it.kind == SeriesKind.MANGA }.sumOf { it.entriesRead },
        episodesWatched = series.filter { it.kind == SeriesKind.ANIME }.sumOf { it.entriesRead },
        topCodexName = topCodex?.top?.name,
        topTags = tags?.distinctiveTags.orEmpty().take(SUMMARY_TAGS).map(WrappedTag::tag),
        topCreator = tags?.topCreator?.name,
        topSource = topSavedSource(library) ?: topWatchedSource(statistics),
    )
}

internal fun topSavedSource(library: YearLibrary): SourceKey? =
    topSource(library.savedAt.keys.groupingBy(PostId::source).eachCount().mapValues { it.value.toLong() })

internal fun topWatchedSource(statistics: LifetimeStatistics): SourceKey? = topSource(statistics.watchedBySource)

private fun topSource(counts: Map<SourceKey, Long>): SourceKey? = counts.entries.filter { it.value > 0L }
    .sortedWith(compareByDescending<Map.Entry<SourceKey, Long>> { it.value }.thenBy { it.key.id }).firstOrNull()?.key

private fun activeHistoryDays(statistics: LifetimeStatistics, year: Int): List<LocalDate> =
    statistics.history.filter { (date, day) -> date.year == year && day.active }.keys.sorted()

private val DailyActivity.active: Boolean
    get() = appOpenCount > 0L || totalForegroundMs > 0L || watchedPostCount > 0L || searchCount > 0L

private fun longestStreak(days: List<LocalDate>): WrappedStreak? {
    var best: WrappedStreak? = null
    var start: LocalDate? = null
    var previous: LocalDate? = null
    for (day in days) {
        if (previous == null || day != previous.plusDays(1)) start = day
        val runStart = start ?: day
        val length = (day.toEpochDay() - runStart.toEpochDay() + 1).toInt()
        if (best == null || length > best.days) best = WrappedStreak(runStart, day, length)
        previous = day
    }
    return best
}

internal fun localDate(epochMs: Long, zoneId: ZoneId): LocalDate = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()

private fun percentageOf(count: Int, total: Int): Int = if (total <= 0) 0 else (count * 100.0 / total).roundToInt()

private fun saturatingAdd(first: Long, second: Long): Long = if (first > Long.MAX_VALUE - second) Long.MAX_VALUE else first + second

private const val COVER_POSTS = 6
private const val COVERAGE_GRACE_DAY = 15
private const val MIN_STREAK_DAYS = 3
private const val BULK_WINDOW_MS = 60_000L
private const val BULK_IMPORT_MIN_ITEMS = 20
private const val CODEX_RUNNERS_UP = 4
private const val CODEX_COVER_POSTS = 3
private const val REVISITED_POSTS = 4
private const val TOP_SOURCES = 5
private const val SOURCE_HIGHLIGHT_POSTS = 4
private const val SERIES_RUNNERS_UP = 9
private const val SERIES_GENRES = 4
private const val MAX_ANIME_EPISODE_MS = 12L * 60L * 60L * 1_000L
private const val SUMMARY_ART_POSTS = 4
private const val SUMMARY_TAGS = 3
