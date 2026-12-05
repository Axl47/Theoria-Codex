package com.theoriacodex.app.statistics

import com.theoriacodex.data.repository.CodexStatistics
import com.theoriacodex.data.repository.CodexPostStatistics
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.StatisticsTagKey
import com.theoriacodex.data.repository.UsageDurationDelta
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceTagKey
import com.theoriacodex.data.repository.rankedStatisticsPosts
import com.theoriacodex.data.repository.DailyActivity
import com.theoriacodex.data.repository.DailyUsageDuration
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ScopedUsageDurationDelta
import com.theoriacodex.data.repository.SearchedTagKey
import com.theoriacodex.data.repository.StatisticsCoverage
import com.theoriacodex.data.repository.YearlyStatistics
import com.theoriacodex.data.repository.computeCoverage
import com.theoriacodex.data.repository.retainedHistory
import com.theoriacodex.data.repository.yearHistory
import com.theoriacodex.data.repository.withDailyUsage
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

data class SourceStatistic(
    val source: SourceKey,
    val count: Long,
    val percentage: Int,
)

data class TagStatistic(
    val key: StatisticsTagKey,
    val count: Long,
    val percentage: Int,
)

data class CodexUsageStatistic(
    val codexId: String,
    val name: String,
    val entryCount: Long,
)

data class CodexStatisticsSummary(
    val codexId: String,
    val name: String,
    val entries: Long,
    val browsingMs: Long,
    val watchingMs: Long,
    val postsSeen: Long,
    val topOpened: List<CodexPostStatistic>,
    val topVideos: List<CodexPostStatistic>,
    val topImages: List<CodexPostStatistic>,
    val posts: Map<String, CodexPostStatistics> = emptyMap(),
    val thumbnails: Map<String, String> = emptyMap(),
)

data class CodexPostStatistic(
    val key: String,
    val label: String,
    val value: Long,
    val percentage: Int,
    val thumbnail: String? = null,
)

data class DailyStatistic(
    val date: LocalDate,
    val appOpenCount: Long = 0L,
    val totalForegroundMs: Long = 0L,
    val browsingMs: Long = 0L,
    val watchingMs: Long = 0L,
    val codexMs: Long = 0L,
    val readingMs: Long = 0L,
    val animeMs: Long = 0L,
    val watchedPostCount: Long = 0L,
    val searchCount: Long = 0L,
)

data class ProfileOverallStatistics(
    val totalForegroundMs: Long = 0L,
    val browsingMs: Long = 0L,
    val watchingMs: Long = 0L,
    val codexMs: Long = 0L,
    val readingMs: Long = 0L,
    val animeMs: Long = 0L,
    val appOpenCount: Long = 0L,
    val watchedPostCount: Long = 0L,
    val savedPostIds: Set<PostId> = emptySet(),
    val searchCount: Long = 0L,
)

data class ProfileStatistics(
    val profileId: String,
    val name: String,
    val codices: List<CodexStatisticsSummary>,
    val overall: ProfileOverallStatistics = ProfileOverallStatistics(),
)

data class StatisticsSummary(
    val profileId: String = DEFAULT_MAIN_PROFILE_ID,
    val history: List<DailyStatistic> = emptyList(),
    val codices: List<CodexStatisticsSummary> = emptyList(),
    val profiles: List<ProfileStatistics> = emptyList(),
    val appOpenCount: Long = 0L,
    val totalForegroundMs: Long = 0L,
    val browsingMs: Long = 0L,
    val watchingMs: Long = 0L,
    val codexMs: Long = 0L,
    val readingMs: Long = 0L,
    val animeMs: Long = 0L,
    val watchedPostCount: Long = 0L,
    val watchedSources: List<SourceStatistic> = emptyList(),
    val savedPostCount: Long = 0L,
    val savedSources: List<SourceStatistic> = emptyList(),
    val forYouSaveCount: Long = 0L,
    val postUrlCopyCount: Long = 0L,
    val searchCount: Long = 0L,
    val searchSources: List<SourceStatistic> = emptyList(),
    val topWatchedTags: List<TagStatistic> = emptyList(),
    val topSavedTags: List<TagStatistic> = emptyList(),
    val mostUsedCodex: CodexUsageStatistic? = null,
    val leastUsedCodex: CodexUsageStatistic? = null,
    val topCodexSources: List<SourceStatistic> = emptyList(),
)

data class SavedContentStatistics(
    val codices: List<Codex> = emptyList(),
    val postCount: Long = 0L,
    val sources: List<SourceStatistic> = emptyList(),
    val tags: List<TagStatistic> = emptyList(),
)

data class SearchedTagStatistic(
    val key: SearchedTagKey,
    val count: Long,
    val percentage: Int,
)

data class YearlyStatisticsSummary(
    val profileId: String,
    val year: Int,
    val coverage: StatisticsCoverage = StatisticsCoverage(),
    val history: List<DailyStatistic> = emptyList(),
    val codices: List<CodexStatisticsSummary> = emptyList(),
    val appOpenCount: Long = 0L,
    val totalForegroundMs: Long = 0L,
    val browsingMs: Long = 0L,
    val watchingMs: Long = 0L,
    val codexMs: Long = 0L,
    val readingMs: Long = 0L,
    val animeMs: Long = 0L,
    val watchedPostCount: Long = 0L,
    val watchedSources: List<SourceStatistic> = emptyList(),
    val forYouSaveCount: Long = 0L,
    val postUrlCopyCount: Long = 0L,
    val searchCount: Long = 0L,
    val searchSources: List<SourceStatistic> = emptyList(),
    val topWatchedTags: List<TagStatistic> = emptyList(),
    val topSearchedTags: List<SearchedTagStatistic> = emptyList(),
    val watchedTagFloors: Map<SourceKey, Long> = emptyMap(),
    val thumbnails: Map<String, String> = emptyMap(),
)

object StatisticsProjection {
    fun build(
        lifetime: LifetimeStatistics,
        liveUsage: UsageDurationDelta = UsageDurationDelta(),
        codices: List<Codex> = emptyList(),
        postsByCodex: Map<String, List<Post>> = emptyMap(),
        savedContent: SavedContentStatistics = prepareContent(codices, postsByCodex),
        profileId: String = DEFAULT_MAIN_PROFILE_ID,
    ): StatisticsSummary {
        val codexUsage = savedContent.codices.map { codex ->
            CodexUsageStatistic(
                codexId = codex.codexId,
                name = codex.name,
                entryCount = lifetime.codexEntryCounts[codex.codexId] ?: 0L,
            )
        }
        return StatisticsSummary(
            profileId = profileId,
            history = dailyRows(lifetime.history.withDailyUsage(liveUsage.dailyUsage).retainedHistory(LocalDate.now())),
            codices = codexStatistics(lifetime, savedContent.codices),
            appOpenCount = lifetime.appOpenCount,
            totalForegroundMs = lifetime.totalForegroundMs.saturatingAdd(liveUsage.totalMs),
            browsingMs = lifetime.browsingMs.saturatingAdd(liveUsage.browsingMs),
            watchingMs = lifetime.watchingMs.saturatingAdd(liveUsage.watchingMs),
            codexMs = lifetime.codexMs.saturatingAdd(liveUsage.codexMs),
            readingMs = lifetime.readingMs.saturatingAdd(liveUsage.readingMs),
            animeMs = lifetime.animeMs.saturatingAdd(liveUsage.animeMs),
            watchedPostCount = lifetime.watchedPostCount,
            watchedSources = sourceRows(lifetime.watchedBySource, lifetime.watchedPostCount),
            savedPostCount = savedContent.postCount,
            savedSources = savedContent.sources,
            forYouSaveCount = lifetime.forYouSaveCount,
            postUrlCopyCount = lifetime.postUrlCopyCount,
            searchCount = lifetime.searchCount,
            searchSources = sourceRows(lifetime.searchesBySource, lifetime.searchCount),
            topWatchedTags = tagRows(lifetime.watchedByTag, lifetime.watchedPostCount, TOP_TAG_LIMIT),
            topSavedTags = savedContent.tags,
            mostUsedCodex = codexUsage.sortedWith(
                compareByDescending<CodexUsageStatistic> { row -> row.entryCount }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { row -> row.name }
                    .thenBy { row -> row.codexId }
            ).firstOrNull(),
            leastUsedCodex = codexUsage.sortedWith(
                compareBy<CodexUsageStatistic> { row -> row.entryCount }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { row -> row.name }
                    .thenBy { row -> row.codexId }
            ).firstOrNull(),
            topCodexSources = savedContent.sources,
        )
    }

    fun buildYear(
        yearly: YearlyStatistics,
        codices: List<Codex> = emptyList(),
        liveUsage: ScopedUsageDurationDelta = ScopedUsageDurationDelta(yearly.profileId),
        topTagLimit: Int = DEFAULT_YEARLY_TOP_TAG_LIMIT,
    ): YearlyStatisticsSummary {
        val statistics = yearly.statistics
        val live = if (liveUsage.profileId == yearly.profileId) {
            liveUsage.delta.dailyUsage.filter { slice -> slice.date.year == yearly.year }
        } else {
            emptyList()
        }
        val mergedHistory = statistics.history.withDailyUsage(live).yearHistory(yearly.year).toSortedMap()
        val totalForegroundMs = statistics.totalForegroundMs.saturatingAdd(live.usageSum { it.totalMs })
        val browsingMs = statistics.browsingMs.saturatingAdd(live.usageSum { it.browsingMs })
        val watchingMs = statistics.watchingMs.saturatingAdd(live.usageSum { it.watchingMs })
        val codexMs = statistics.codexMs.saturatingAdd(live.usageSum { it.codexMs })
        val readingMs = statistics.readingMs.saturatingAdd(live.usageSum { it.readingMs })
        val animeMs = statistics.animeMs.saturatingAdd(live.usageSum { it.animeMs })
        val coverage = if (live.isEmpty()) {
            yearly.coverage
        } else {
            computeCoverage(
                statistics.copy(
                    history = mergedHistory,
                    totalForegroundMs = totalForegroundMs,
                    browsingMs = browsingMs,
                    watchingMs = watchingMs,
                    codexMs = codexMs,
                    readingMs = readingMs,
                    animeMs = animeMs,
                ),
            )
        }
        val limit = topTagLimit.coerceAtLeast(0)
        return YearlyStatisticsSummary(
            profileId = yearly.profileId,
            year = yearly.year,
            coverage = coverage,
            history = dailyRows(mergedHistory),
            codices = yearCodexStatistics(statistics, codices),
            appOpenCount = statistics.appOpenCount,
            totalForegroundMs = totalForegroundMs,
            browsingMs = browsingMs,
            watchingMs = watchingMs,
            codexMs = codexMs,
            readingMs = readingMs,
            animeMs = animeMs,
            watchedPostCount = statistics.watchedPostCount,
            watchedSources = sourceRows(statistics.watchedBySource, statistics.watchedPostCount),
            forYouSaveCount = statistics.forYouSaveCount,
            postUrlCopyCount = statistics.postUrlCopyCount,
            searchCount = statistics.searchCount,
            searchSources = sourceRows(statistics.searchesBySource, statistics.searchCount),
            topWatchedTags = tagRows(statistics.watchedByTag, statistics.watchedPostCount, limit),
            topSearchedTags = searchedTagRows(statistics.searchesByTag, statistics.searchCount, limit),
            watchedTagFloors = statistics.watchedTagFloors,
            thumbnails = statistics.thumbnails,
        )
    }

    fun prepareContent(codices: List<Codex>, postsByCodex: Map<String, List<Post>>): SavedContentStatistics =
        prepareContent(codices, codices.flatMap { postsByCodex[it.codexId].orEmpty() })

    fun prepareContent(codices: List<Codex>, posts: List<Post>): SavedContentStatistics {
        val savedPosts = posts.distinctBy(Post::id)
        val savedCount = savedPosts.size.toLong()
        val savedSourceCounts = savedPosts.groupingBy { post -> post.id.source }.eachCount()
            .mapValues { (_, count) -> count.toLong() }
        val savedTagCounts = savedPosts
            .flatMap { post -> statisticsTagsForPost(post).map { tag -> StatisticsTagKey(post.id.source, tag) } }
            .groupingBy { key -> key }
            .eachCount()
            .mapValues { (_, count) -> count.toLong() }
        return SavedContentStatistics(codices, savedCount, sourceRows(savedSourceCounts, savedCount),
            tagRows(savedTagCounts, savedCount, TOP_TAG_LIMIT))
    }

    private fun sourceRows(counts: Map<SourceKey, Long>, denominator: Long): List<SourceStatistic> {
        return counts.entries.asSequence()
            .filter { (_, count) -> count > 0L }
            .sortedWith(compareByDescending<Map.Entry<SourceKey, Long>> { entry -> entry.value }
                .thenBy { entry -> entry.key.id })
            .map { (source, count) -> SourceStatistic(source, count, percentage(count, denominator)) }
            .toList()
    }

    private fun tagRows(counts: Map<StatisticsTagKey, Long>, denominator: Long, limit: Int): List<TagStatistic> {
        return counts.entries.asSequence()
            .filter { (key, count) -> key.tag.isNotBlank() && count > 0L }
            .sortedWith(compareByDescending<Map.Entry<StatisticsTagKey, Long>> { entry -> entry.value }
                .thenBy { entry -> entry.key.source.id }
                .thenBy { entry -> entry.key.tag })
            .take(limit)
            .map { (key, count) -> TagStatistic(key, count, percentage(count, denominator)) }
            .toList()
    }

    private fun searchedTagRows(counts: Map<SearchedTagKey, Long>, denominator: Long, limit: Int): List<SearchedTagStatistic> =
        counts.entries.asSequence()
            .filter { (key, count) -> key.term.value.isNotBlank() && count > 0L }
            .sortedWith(compareByDescending<Map.Entry<SearchedTagKey, Long>> { entry -> entry.value }
                .thenBy { entry -> entry.key.source.id }
                .thenBy { entry -> entry.key.term.facet }
                .thenBy { entry -> entry.key.term.sourceNamespace.orEmpty() }
                .thenBy { entry -> entry.key.term.value })
            .take(limit)
            .map { (key, count) -> SearchedTagStatistic(key, count, percentage(count, denominator)) }
            .toList()
}

fun StatisticsSummary.withLiveUsage(usage: ScopedUsageDurationDelta): StatisticsSummary =
    if (usage.profileId != profileId) this else withLiveUsage(usage.delta)

fun StatisticsSummary.withLiveUsage(usage: UsageDurationDelta): StatisticsSummary = copy(
    history = dailyRows(history.associate { it.date to DailyActivity(it.appOpenCount, it.totalForegroundMs,
        it.browsingMs, it.watchingMs, it.codexMs, it.readingMs, it.animeMs, it.watchedPostCount, it.searchCount) }
        .withDailyUsage(usage.dailyUsage).retainedHistory(LocalDate.now())),
    totalForegroundMs = totalForegroundMs.saturatingAdd(usage.totalMs),
    browsingMs = browsingMs.saturatingAdd(usage.browsingMs),
    watchingMs = watchingMs.saturatingAdd(usage.watchingMs),
    codexMs = codexMs.saturatingAdd(usage.codexMs),
    readingMs = readingMs.saturatingAdd(usage.readingMs),
    animeMs = animeMs.saturatingAdd(usage.animeMs),
)

fun statisticsTagsForPost(post: Post): Set<String> {
    val rawTags = post.taxonomy
        .asSequence()
        .filter { term -> term.facet == SearchFacet.TAG }
        .map { term -> term.value }
        .toList()
        .ifEmpty { post.canonicalTags }
    return rawTags.mapNotNullTo(linkedSetOf()) { tag ->
        sourceTagKey(post.id.source, tag).takeIf(String::isNotBlank)
    }
}

fun formatStatisticsDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return "%dh %02dm %02ds".format(Locale.getDefault(), hours, minutes, seconds)
}

private fun percentage(count: Long, denominator: Long): Int {
    if (count <= 0L || denominator <= 0L) return 0
    return ((count.toDouble() / denominator.toDouble()) * 100.0).roundToInt().coerceAtLeast(0)
}

private fun Long.saturatingAdd(delta: Long): Long {
    val normalizedDelta = delta.coerceAtLeast(0L)
    return if (this > Long.MAX_VALUE - normalizedDelta) Long.MAX_VALUE else this + normalizedDelta
}

private fun List<DailyUsageDuration>.usageSum(counter: (UsageDurationDelta) -> Long): Long =
    fold(0L) { sum, slice -> sum.saturatingAdd(counter(slice.usage)) }

private const val TOP_TAG_LIMIT = 5
const val DEFAULT_YEARLY_TOP_TAG_LIMIT = 10

private val SYSTEM_CODEX_NAMES = mapOf(
    "system:saved" to "Saved",
    "system:followed" to "Followed",
    "system:saved-searches" to "Saved Searches",
)
private const val DELETED_CODEX_NAME = "Deleted Codex"

private val CODEX_SUMMARY_ORDER = compareByDescending<CodexStatisticsSummary> { it.watchingMs }
    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.codexId }

fun codexStatistics(lifetime: LifetimeStatistics, codices: List<Codex>): List<CodexStatisticsSummary> =
    codices.map { codex -> codexSummary(lifetime, codex.codexId, codex.name) }.sortedWith(CODEX_SUMMARY_ORDER)

private fun yearCodexStatistics(statistics: LifetimeStatistics, codices: List<Codex>): List<CodexStatisticsSummary> {
    val liveNames = codices.associate { it.codexId to it.name }
    return (statistics.codexStatistics.keys + statistics.codexEntryCounts.keys).map { codexId ->
        val name = liveNames[codexId]?.takeIf(String::isNotBlank)
            ?: statistics.codexStatistics[codexId]?.name?.takeIf(String::isNotBlank)
            ?: SYSTEM_CODEX_NAMES[codexId]
            ?: DELETED_CODEX_NAME
        codexSummary(statistics, codexId, name)
    }.sortedWith(CODEX_SUMMARY_ORDER)
}

private fun codexSummary(statistics: LifetimeStatistics, codexId: String, name: String): CodexStatisticsSummary {
    val stats = statistics.codexStatistics[codexId] ?: CodexStatistics()
    return CodexStatisticsSummary(
        codexId, name, statistics.codexEntryCounts[codexId] ?: 0L,
        stats.browsingMs, stats.watchingMs, stats.posts.values.sumOf { it.opens },
        codexPostRows(stats.posts, statistics.thumbnails) { it.opens },
        codexPostRows(stats.posts, statistics.thumbnails) { it.videoMs },
        codexPostRows(stats.posts, statistics.thumbnails) { it.imageMs },
        stats.posts,
        statistics.thumbnails,
    )
}

private fun codexPostRows(
    posts: Map<String, CodexPostStatistics>,
    thumbnails: Map<String, String>,
    value: (CodexPostStatistics) -> Long,
): List<CodexPostStatistic> {
    val total = posts.values.sumOf(value)
    return rankedStatisticsPosts(posts, value).map { (key, post) ->
        CodexPostStatistic(key, post.label.ifBlank { key }, value(post), percentage(value(post), total), thumbnails[key])
    }
}

fun statisticsCodexId(context: ViewerLaunchContext?): String? =
    context?.takeIf { it.streamSource == ViewerStreamSource.CODEX }
        ?.queryHash?.takeIf { it.startsWith("codex:") }?.removePrefix("codex:")?.takeIf(String::isNotBlank)

fun statisticsPostKey(id: PostId): String = "${id.source.id}:${id.sourcePostId}"

private fun dailyRows(history: Map<LocalDate, DailyActivity>): List<DailyStatistic> =
    history.map { (date, day) -> DailyStatistic(
        date, day.appOpenCount, day.totalForegroundMs, day.browsingMs, day.watchingMs,
        day.codexMs, day.readingMs, day.animeMs, day.watchedPostCount, day.searchCount,
    ) }
