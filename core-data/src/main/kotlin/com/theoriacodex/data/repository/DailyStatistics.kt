package com.theoriacodex.data.repository

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val STATISTICS_HISTORY_DAYS = 400L
private const val MAX_SPLIT_DAYS = 3_660L

@Serializable
data class DailyActivity(
    @SerialName("appOpenCount") val appOpenCount: Long = 0L,
    @SerialName("totalForegroundMs") val totalForegroundMs: Long = 0L,
    @SerialName("browsingMs") val browsingMs: Long = 0L,
    @SerialName("watchingMs") val watchingMs: Long = 0L,
    @SerialName("codexMs") val codexMs: Long = 0L,
    @SerialName("readingMs") val readingMs: Long = 0L,
    @SerialName("animeMs") val animeMs: Long = 0L,
    @SerialName("watchedPostCount") val watchedPostCount: Long = 0L,
    @SerialName("searchCount") val searchCount: Long = 0L,
) {
    inline fun combine(other: DailyActivity, op: (Long, Long) -> Long): DailyActivity = DailyActivity(
        appOpenCount = op(appOpenCount, other.appOpenCount),
        totalForegroundMs = op(totalForegroundMs, other.totalForegroundMs),
        browsingMs = op(browsingMs, other.browsingMs),
        watchingMs = op(watchingMs, other.watchingMs),
        codexMs = op(codexMs, other.codexMs),
        readingMs = op(readingMs, other.readingMs),
        animeMs = op(animeMs, other.animeMs),
        watchedPostCount = op(watchedPostCount, other.watchedPostCount),
        searchCount = op(searchCount, other.searchCount),
    )

    operator fun plus(other: DailyActivity): DailyActivity = combine(other, Long::saturatingAdd)
}

internal inline fun DailyActivity.map(transform: (Long) -> Long): DailyActivity = combine(this) { value, _ -> transform(value) }

internal fun DailyActivity.normalizeNonNegative(): DailyActivity = map { it.coerceAtLeast(0L) }

internal fun DailyActivity.isNonNegative(): Boolean = this == normalizeNonNegative()

internal fun DailyActivity.beyond(dated: DailyActivity): DailyActivity = combine(dated) { total, day -> (total - day).coerceAtLeast(0L) }

fun Iterable<DailyActivity>.total(): DailyActivity = fold(DailyActivity(), DailyActivity::plus)

data class DailyUsageDuration(val date: LocalDate, val usage: DailyActivity)

@JvmName("usageTotal")
fun Iterable<DailyUsageDuration>.total(): DailyActivity = map(DailyUsageDuration::usage).total()

fun splitDailyUsage(start: Instant, zone: ZoneId, usage: DailyActivity): List<DailyUsageDuration> {
    if (usage.totalForegroundMs <= 0L) return emptyList()
    val end = start.plusMillis(usage.totalForegroundMs)
    var cursor = maxOf(start, end.atZone(zone).toLocalDate().minusDays(MAX_SPLIT_DAYS - 1)
        .atStartOfDay(zone).toInstant())
    val result = mutableListOf<DailyUsageDuration>()
    while (cursor < end) {
        val date = cursor.atZone(zone).toLocalDate()
        val boundary = minOf(end, date.plusDays(1).atStartOfDay(zone).toInstant())
        val offset = java.time.Duration.between(start, cursor).toMillis()
        val nextOffset = java.time.Duration.between(start, boundary).toMillis()
        result += DailyUsageDuration(date, usage.normalizeNonNegative().map { minOf(it, nextOffset) - minOf(it, offset) })
        cursor = boundary
    }
    return result
}

fun Map<LocalDate, DailyActivity>.withDailyUsage(usage: List<DailyUsageDuration>): Map<LocalDate, DailyActivity> =
    usage.fold(this) { history, slice ->
        history.updateDay(slice.date) { day -> day + slice.usage }
    }

internal fun Map<LocalDate, DailyActivity>.updateDay(
    date: LocalDate,
    update: (DailyActivity) -> DailyActivity,
): Map<LocalDate, DailyActivity> = this + (date to update(this[date] ?: DailyActivity()))

fun Map<LocalDate, DailyActivity>.retainedHistory(today: LocalDate): Map<LocalDate, DailyActivity> =
    filterKeys { it >= today.minusDays(STATISTICS_HISTORY_DAYS - 1) }
        .toSortedMap().entries.toList().takeLast(STATISTICS_HISTORY_DAYS.toInt()).associate { it.toPair() }

fun Map<LocalDate, DailyActivity>.yearHistory(year: Int): Map<LocalDate, DailyActivity> = filterKeys { it.year == year }

fun deriveLifetimeHistory(years: Map<Int, YearlyStatistics>, today: LocalDate): Map<LocalDate, DailyActivity> =
    years.values.fold(emptyMap<LocalDate, DailyActivity>()) { history, year -> history + year.statistics.history }
        .retainedHistory(today)
