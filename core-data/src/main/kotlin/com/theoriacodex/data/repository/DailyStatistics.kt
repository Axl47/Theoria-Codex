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
)

data class DailyUsageDuration(val date: LocalDate, val usage: UsageDurationDelta)

fun splitDailyUsage(start: Instant, zone: ZoneId, usage: UsageDurationDelta): List<DailyUsageDuration> {
    if (usage.totalMs <= 0L) return emptyList()
    val end = start.plusMillis(usage.totalMs)
    var cursor = maxOf(start, end.atZone(zone).toLocalDate().minusDays(MAX_SPLIT_DAYS - 1)
        .atStartOfDay(zone).toInstant())
    val result = mutableListOf<DailyUsageDuration>()
    while (cursor < end) {
        val date = cursor.atZone(zone).toLocalDate()
        val boundary = minOf(end, date.plusDays(1).atStartOfDay(zone).toInstant())
        val offset = java.time.Duration.between(start, cursor).toMillis()
        val nextOffset = java.time.Duration.between(start, boundary).toMillis()
        fun part(value: Long): Long = minOf(value.coerceAtLeast(0L), nextOffset) -
            minOf(value.coerceAtLeast(0L), offset)
        result += DailyUsageDuration(date, UsageDurationDelta(
            totalMs = nextOffset - offset,
            browsingMs = part(usage.browsingMs),
            watchingMs = part(usage.watchingMs),
            codexMs = part(usage.codexMs),
            readingMs = part(usage.readingMs),
            animeMs = part(usage.animeMs),
        ))
        cursor = boundary
    }
    return result
}

fun Map<LocalDate, DailyActivity>.withDailyUsage(usage: List<DailyUsageDuration>): Map<LocalDate, DailyActivity> =
    usage.fold(this) { history, slice ->
        history.updateDay(slice.date) { day -> day.copy(
            totalForegroundMs = day.totalForegroundMs.saturatingAdd(slice.usage.totalMs),
            browsingMs = day.browsingMs.saturatingAdd(slice.usage.browsingMs),
            watchingMs = day.watchingMs.saturatingAdd(slice.usage.watchingMs),
            codexMs = day.codexMs.saturatingAdd(slice.usage.codexMs),
            readingMs = day.readingMs.saturatingAdd(slice.usage.readingMs),
            animeMs = day.animeMs.saturatingAdd(slice.usage.animeMs),
        ) }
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
