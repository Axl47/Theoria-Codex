package com.theoriacodex.data.repository

import java.time.LocalDate

internal val STATISTICS_YEAR_RANGE = 1970..9999

private val DAILY_COUNTERS: List<Pair<(LifetimeStatistics) -> Long, (DailyActivity) -> Long>> = listOf(
    LifetimeStatistics::appOpenCount to DailyActivity::appOpenCount,
    LifetimeStatistics::totalForegroundMs to DailyActivity::totalForegroundMs,
    LifetimeStatistics::browsingMs to DailyActivity::browsingMs,
    LifetimeStatistics::watchingMs to DailyActivity::watchingMs,
    LifetimeStatistics::codexMs to DailyActivity::codexMs,
    LifetimeStatistics::readingMs to DailyActivity::readingMs,
    LifetimeStatistics::animeMs to DailyActivity::animeMs,
    LifetimeStatistics::watchedPostCount to DailyActivity::watchedPostCount,
    LifetimeStatistics::searchCount to DailyActivity::searchCount,
)

internal fun parseStatisticsYear(key: String): Int {
    require(key.length == 4 && key.all { it in '0'..'9' }) { "Statistics year must be four digits" }
    return key.toInt().also { require(it in STATISTICS_YEAR_RANGE) { "Statistics year is out of range" } }
}

internal fun DailyActivity.isNonNegative(): Boolean =
    DAILY_COUNTERS.all { (_, daily) -> daily(this) >= 0L }

internal fun LifetimeStatistics.hasActivity(): Boolean =
    copy(searchesByTagSeeded = false, searchesByTypedTagSeeded = false, hasUndatedLegacyActivity = false) != LifetimeStatistics()

internal fun YearlyStatistics.hasActivity(): Boolean = statistics.hasActivity()

internal fun Collection<DailyActivity>.saturatingSum(counter: (DailyActivity) -> Long): Long =
    fold(0L) { sum, day -> sum.saturatingAdd(counter(day)) }

fun computeCoverage(statistics: LifetimeStatistics): StatisticsCoverage {
    val dates = statistics.history.keys
    val days = statistics.history.values
    val undatedDaily = DAILY_COUNTERS.any { (total, daily) -> total(statistics) > days.saturatingSum(daily) }
    val undatedOther = dates.isEmpty() && (
        statistics.watchedBySource.isNotEmpty() || statistics.searchesBySource.isNotEmpty() ||
            statistics.forYouSearchCount > 0L || statistics.forYouSaveCount > 0L || statistics.postUrlCopyCount > 0L ||
            statistics.codexEntryCounts.isNotEmpty() || statistics.codexStatistics.isNotEmpty() ||
            statistics.watchedByTag.isNotEmpty() || statistics.searchesByTag.isNotEmpty()
        )
    return StatisticsCoverage(
        firstDatedActivity = dates.minOrNull(),
        lastDatedActivity = dates.maxOrNull(),
        recordedDays = dates.size,
        hasUndatedLegacyActivity = statistics.hasUndatedLegacyActivity || undatedDaily || undatedOther,
    )
}

internal fun yearlyStatistics(profileId: String, year: Int, statistics: LifetimeStatistics): YearlyStatistics {
    val normalized = StatisticsPolicies.normalize(statistics, YEARLY_WATCHED_TAGS_PER_SOURCE)
        .copy(history = statistics.history.yearHistory(year))
    return YearlyStatistics(profileId, year, normalized, computeCoverage(normalized))
}

internal fun canonicalLifetime(statistics: LifetimeStatistics): LifetimeStatistics =
    StatisticsPolicies.normalize(statistics).copy(history = emptyMap(), hasUndatedLegacyActivity = false)

internal fun ProfileStatisticsSnapshot.updateLifetime(transform: (LifetimeStatistics) -> LifetimeStatistics) =
    copy(lifetime = canonicalLifetime(transform(lifetime)))

internal fun ProfileStatisticsSnapshot.updateYear(
    profileId: String,
    year: Int,
    transform: (LifetimeStatistics) -> LifetimeStatistics,
) = copy(years = years + (year to yearlyStatistics(profileId, year, transform(years[year]?.statistics ?: LifetimeStatistics()))))

internal fun ProfileStatisticsSnapshot.record(
    profileId: String,
    date: LocalDate,
    transform: (LifetimeStatistics, LocalDate, Int) -> LifetimeStatistics,
): ProfileStatisticsSnapshot {
    val updated = updateLifetime { transform(it, date, WATCHED_TAGS_PER_SOURCE) }
    if (date.year !in STATISTICS_YEAR_RANGE) return updated
    return updated.updateYear(profileId, date.year) { year ->
        transform(year, date, YEARLY_WATCHED_TAGS_PER_SOURCE).let { it.copy(history = it.history.updateDay(date) { day -> day }) }
    }
}

internal fun ProfileStatisticsSnapshot.addUsage(
    profileId: String,
    dailyUsage: List<DailyUsageDuration>,
    target: CodexUsageTarget?,
): ProfileStatisticsSnapshot = dailyUsage.filter { it.date.year in STATISTICS_YEAR_RANGE }
    .groupBy { it.date.year }.entries.fold(
        updateLifetime { StatisticsPolicies.addUsage(it, dailyUsage, target) },
    ) { snapshot, (year, slices) -> snapshot.updateYear(profileId, year) { StatisticsPolicies.addUsage(it, slices, target) } }

internal fun ProfileStatisticsSnapshot.addCodexOnlyUsage(
    profileId: String,
    dailyUsage: List<DailyUsageDuration>,
    target: CodexUsageTarget,
): ProfileStatisticsSnapshot {
    val totalMs = dailyUsage.fold(0L) { sum, slice -> sum.saturatingAdd(slice.usage.totalMs) }
    val withLifetime = updateLifetime { StatisticsPolicies.addCodexUsage(it, target, totalMs) }
    return dailyUsage.filter { it.date.year in STATISTICS_YEAR_RANGE }
        .groupBy { it.date.year }.entries.fold(withLifetime) { snapshot, (year, slices) ->
            val yearMs = slices.fold(0L) { sum, slice -> sum.saturatingAdd(slice.usage.totalMs) }
            snapshot.updateYear(profileId, year) { current ->
                val withCodex = StatisticsPolicies.addCodexUsage(current, target, yearMs)
                slices.fold(withCodex) { acc, slice ->
                    acc.copy(history = acc.history.updateDay(slice.date) { day -> day })
                }
            }
        }
}

internal fun profileSnapshotFromYears(
    profileId: String,
    years: Map<Int, LifetimeStatistics>,
    watchedTags: LifetimeStatistics,
): ProfileStatisticsSnapshot {
    val yearly = years.mapValues { (year, statistics) -> yearlyStatistics(profileId, year, statistics) }
    val total = yearly.entries.sortedByDescending { it.key }
        .fold(LifetimeStatistics()) { sum, (_, year) -> StatisticsPolicies.sum(sum, year.statistics) }
    return ProfileStatisticsSnapshot(
        lifetime = canonicalLifetime(
            total.copy(watchedByTag = watchedTags.watchedByTag, watchedTagFloors = watchedTags.watchedTagFloors),
        ),
        years = yearly,
    )
}

internal fun mergeRestoredProfiles(
    current: Map<String, ProfileStatisticsSnapshot>,
    imported: Map<String, ProfileStatisticsSnapshot>,
): Map<String, ProfileStatisticsSnapshot> = imported.filterKeys(String::isNotBlank).entries.fold(current) { profiles, (profileId, incoming) ->
    val existing = profiles[profileId] ?: ProfileStatisticsSnapshot()
    val years = (existing.years.keys + incoming.years.keys).associateWith { year ->
        val mine = existing.years[year]?.statistics
        val theirs = incoming.years[year]?.statistics
        if (mine != null && theirs != null) StatisticsPolicies.mergeRestored(mine, theirs) else mine ?: requireNotNull(theirs)
    }
    val tags = StatisticsPolicies.mergeRestored(existing.lifetime, incoming.lifetime)
    profiles + (profileId to profileSnapshotFromYears(profileId, years, tags))
}

internal fun claimOrphanedMainProfile(
    profiles: Map<String, ProfileStatisticsSnapshot>,
    primaryProfileId: String,
    existingProfileIds: Set<String>,
): Map<String, ProfileStatisticsSnapshot>? {
    if (primaryProfileId.isBlank() || primaryProfileId == DEFAULT_MAIN_PROFILE_ID) return null
    if (DEFAULT_MAIN_PROFILE_ID in existingProfileIds || primaryProfileId !in existingProfileIds) return null
    val orphaned = profiles[DEFAULT_MAIN_PROFILE_ID] ?: return null
    val current = profiles[primaryProfileId] ?: ProfileStatisticsSnapshot()
    val years = (current.years.keys + orphaned.years.keys).associateWith { year ->
        val mine = current.years[year]?.statistics
        val theirs = orphaned.years[year]?.statistics?.remapOwnedCodicesTo(primaryProfileId)
        if (mine != null && theirs != null) StatisticsPolicies.mergeRestored(mine, theirs) else mine ?: requireNotNull(theirs)
    }
    val tags = StatisticsPolicies.mergeRestored(current.lifetime, orphaned.lifetime)
    return (profiles - DEFAULT_MAIN_PROFILE_ID) + (primaryProfileId to profileSnapshotFromYears(primaryProfileId, years, tags))
}

internal fun LifetimeStatistics.remapOwnedCodicesTo(targetProfileId: String): LifetimeStatistics {
    val remappedStats = linkedMapOf<String, CodexStatistics>()
    codexStatistics.forEach { (id, stats) ->
        val nextId = remapOwnedCodexId(id, targetProfileId)
        remappedStats[nextId] = remappedStats[nextId]?.let { existing -> mergeCodexStatisticsMax(existing, stats) } ?: stats
    }
    val remappedEntries = linkedMapOf<String, Long>()
    codexEntryCounts.forEach { (id, count) ->
        val nextId = remapOwnedCodexId(id, targetProfileId)
        remappedEntries[nextId] = maxOf(remappedEntries[nextId] ?: 0L, count)
    }
    return copy(codexStatistics = remappedStats, codexEntryCounts = remappedEntries)
}

private fun mergeCodexStatisticsMax(first: CodexStatistics, second: CodexStatistics): CodexStatistics = CodexStatistics(
    browsingMs = maxOf(first.browsingMs, second.browsingMs),
    watchingMs = maxOf(first.watchingMs, second.watchingMs),
    posts = (first.posts.keys + second.posts.keys).associateWith { key ->
        val a = first.posts[key]
        val b = second.posts[key]
        if (a != null && b != null) {
            CodexPostStatistics(
                label = a.label.ifBlank { b.label },
                opens = maxOf(a.opens, b.opens),
                videoMs = maxOf(a.videoMs, b.videoMs),
                imageMs = maxOf(a.imageMs, b.imageMs),
            )
        } else {
            a ?: requireNotNull(b)
        }
    },
    name = first.name ?: second.name,
)

private fun remapOwnedCodexId(codexId: String, targetProfileId: String): String {
    if (codexId.startsWith(ProfileLibraryIds.VIRTUAL_CODEX_PREFIX) || ProfileLibraryIds.belongsTo(codexId, targetProfileId)) return codexId
    if (codexId == ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID)) return ProfileLibraryIds.likes(targetProfileId)
    val prefix = "${ProfileLibraryIds.CODEX_PREFIX}_"
    if (codexId.startsWith(prefix)) {
        val tail = codexId.removePrefix(prefix)
        val suffix = tail.substringAfterLast('_').takeIf { '_' in tail && it.isNotBlank() }
        if (suffix != null) return ProfileLibraryIds.codex(targetProfileId, suffix)
    }
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(codexId.toByteArray(Charsets.UTF_8)).toHexString().take(16)
    return ProfileLibraryIds.codex(targetProfileId, "legacy-$digest")
}
