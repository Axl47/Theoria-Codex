package com.theoriacodex.data.repository

internal const val LEGACY_STATISTICS_YEAR = 2026

internal fun migrateLegacyStatistics(
    legacy: LifetimeStatistics,
    allowedProfileIds: Set<String>? = null,
    primaryProfileId: String = DEFAULT_MAIN_PROFILE_ID,
): Map<String, ProfileStatisticsSnapshot> {
    val targetMain = when {
        allowedProfileIds == null -> DEFAULT_MAIN_PROFILE_ID
        DEFAULT_MAIN_PROFILE_ID in allowedProfileIds -> DEFAULT_MAIN_PROFILE_ID
        primaryProfileId in allowedProfileIds -> primaryProfileId
        else -> allowedProfileIds.firstOrNull()
    }
    val ownerOf: (String) -> String? = if (allowedProfileIds == null) {
        ProfileLibraryIds::ownerOf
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
            val base = legacy.copy(codexStatistics = owned.codexStatistics, codexEntryCounts = owned.codexEntryCounts, searchedOn = emptyMap())
            migrateMain(owner, if (owner == DEFAULT_MAIN_PROFILE_ID) base else base.remapOwnedCodicesTo(owner))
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
    val dated = history.values.total()
    val undated = main.copy(
        history = emptyMap(),
        activity = main.activity.beyond(dated),
    )
    val years = (history.keys.map { it.year } + LEGACY_STATISTICS_YEAR).toSortedSet().associateWith { year ->
        val days = history.yearHistory(year)
        val datedYear = LifetimeStatistics(history = days, activity = days.values.total())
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
