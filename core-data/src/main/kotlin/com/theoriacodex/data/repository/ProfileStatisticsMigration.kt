package com.theoriacodex.data.repository

internal const val LEGACY_STATISTICS_YEAR = 2026

internal fun migrateLegacyStatistics(
    legacy: LifetimeStatistics,
    allowedProfileIds: Set<String>? = null,
    primaryProfileId: String = DEFAULT_MAIN_PROFILE_ID,
): Map<String, ProfileStatisticsSnapshot> {
    val targetMain = when {
        allowedProfileIds == null -> primaryProfileId
        primaryProfileId in allowedProfileIds -> primaryProfileId
        DEFAULT_MAIN_PROFILE_ID in allowedProfileIds -> DEFAULT_MAIN_PROFILE_ID
        else -> allowedProfileIds.firstOrNull()
    }
    val ownerOf: (String) -> String? = if (allowedProfileIds == null) {
        { codexId ->
            val raw = ProfileLibraryIds.ownerOf(codexId)
            if (raw == DEFAULT_MAIN_PROFILE_ID || codexId.startsWith(ProfileLibraryIds.VIRTUAL_CODEX_PREFIX)) targetMain else raw
        }
    } else {
        { codexId ->
            ProfileLibraryIds.ownerOf(codexId, allowedProfileIds)
                ?: targetMain.takeIf {
                    ProfileLibraryIds.ownerOf(codexId) == DEFAULT_MAIN_PROFILE_ID || codexId.startsWith(ProfileLibraryIds.VIRTUAL_CODEX_PREFIX)
                }
        }
    }
    val codex = legacy.codexStatistics.entries.mapNotNull { entry -> ownerOf(entry.key)?.let { it to entry } }
        .groupBy({ it.first }, { it.second })
    val entries = legacy.codexEntryCounts.entries.mapNotNull { entry -> ownerOf(entry.key)?.let { it to entry } }
        .groupBy({ it.first }, { it.second })
    val owners = buildSet {
        addAll(codex.keys)
        addAll(entries.keys)
        targetMain?.let(::add)
    }
    return owners.associateWith { owner ->
        val owned = LifetimeStatistics(
            codexStatistics = codex[owner].orEmpty().associate { it.toPair() },
            codexEntryCounts = entries[owner].orEmpty().associate { it.toPair() },
        )
        if (owner == targetMain) {
            migrateMain(owner, legacy.copy(codexStatistics = owned.codexStatistics, codexEntryCounts = owned.codexEntryCounts))
        } else {
            val flagged = owned.copy(hasUndatedLegacyActivity = owned.hasActivity())
            ProfileStatisticsSnapshot(
                lifetime = canonicalLifetime(flagged),
                years = mapOf(LEGACY_STATISTICS_YEAR to yearlyStatistics(owner, LEGACY_STATISTICS_YEAR, flagged)),
            )
        }
    }.filterValues { it.lifetime.hasActivity() || it.years.isNotEmpty() }
}

private fun migrateMain(profileId: String, main: LifetimeStatistics): ProfileStatisticsSnapshot {
    val history = main.history.filterKeys { it.year in STATISTICS_YEAR_RANGE }
    val dated = history.values.dailyTotals()
    val undated = main.copy(
        history = emptyMap(),
        appOpenCount = (main.appOpenCount - dated.appOpenCount).coerceAtLeast(0L),
        totalForegroundMs = (main.totalForegroundMs - dated.totalForegroundMs).coerceAtLeast(0L),
        browsingMs = (main.browsingMs - dated.browsingMs).coerceAtLeast(0L),
        watchingMs = (main.watchingMs - dated.watchingMs).coerceAtLeast(0L),
        codexMs = (main.codexMs - dated.codexMs).coerceAtLeast(0L),
        readingMs = (main.readingMs - dated.readingMs).coerceAtLeast(0L),
        animeMs = (main.animeMs - dated.animeMs).coerceAtLeast(0L),
        watchedPostCount = (main.watchedPostCount - dated.watchedPostCount).coerceAtLeast(0L),
        searchCount = (main.searchCount - dated.searchCount).coerceAtLeast(0L),
    )
    val years = (history.keys.map { it.year } + LEGACY_STATISTICS_YEAR).toSortedSet().associateWith { year ->
        val days = history.yearHistory(year)
        val datedYear = days.values.dailyTotals().copy(history = days)
        if (year == LEGACY_STATISTICS_YEAR) {
            val combined = StatisticsPolicies.sum(datedYear, undated)
            combined.copy(hasUndatedLegacyActivity = computeCoverage(combined).hasUndatedLegacyActivity || undated.hasActivity())
        } else {
            datedYear
        }
    }.filterValues(LifetimeStatistics::hasActivity)
    return ProfileStatisticsSnapshot(
        lifetime = canonicalLifetime(main),
        years = years.mapValues { (year, statistics) -> yearlyStatistics(profileId, year, statistics) },
    )
}

private fun Collection<DailyActivity>.dailyTotals() = LifetimeStatistics(
    appOpenCount = saturatingSum(DailyActivity::appOpenCount),
    totalForegroundMs = saturatingSum(DailyActivity::totalForegroundMs),
    browsingMs = saturatingSum(DailyActivity::browsingMs),
    watchingMs = saturatingSum(DailyActivity::watchingMs),
    codexMs = saturatingSum(DailyActivity::codexMs),
    readingMs = saturatingSum(DailyActivity::readingMs),
    animeMs = saturatingSum(DailyActivity::animeMs),
    watchedPostCount = saturatingSum(DailyActivity::watchedPostCount),
    searchCount = saturatingSum(DailyActivity::searchCount),
)
