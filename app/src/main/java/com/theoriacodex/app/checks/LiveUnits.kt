package com.theoriacodex.app.checks

import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.CheckedUnit
import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.creatorUnits
import com.theoriacodex.data.checks.searchUnits
import com.theoriacodex.data.checks.seriesUnitId
import com.theoriacodex.data.checks.seriesUnits
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

internal class LiveUnits(
    val units: List<CheckedUnit>,
    val series: Map<CheckUnitId, SeriesCheckInput>,
    val pending: Map<CheckUnitId, Set<String>> = emptyMap(),
    val alerts: Map<CheckUnitId, UnitAlert> = emptyMap(),
)

internal fun buildUnits(
    inputs: List<SeriesCheckInput>,
    creators: List<FollowedCreator>,
    aliases: List<List<CreatorProfile>>,
    searches: List<SavedSearchEntry>,
    marks: SavedSearchNewPosts,
    alerts: Map<CheckUnitId, UnitAlert>,
): LiveUnits = LiveUnits(
    seriesUnits(inputs, alerts) + creatorUnits(creators, aliases) + searchUnits(searches, marks.marks),
    inputs.associateBy { seriesUnitId(it.id) },
    creators.associate { CheckUnitId("creator:${it.membershipId}") to it.marks.unannouncedPostIds.toSet() } +
        searches.associate { CheckUnitId("search:${it.id}") to marks.marks[it.id]?.unannouncedPostIds.orEmpty().toSet() },
    alerts,
)

internal suspend fun TheoriaAppContainer.liveUnits(alerts: Map<CheckUnitId, UnitAlert>): LiveUnits {
    val settings = data.settingsRepository.observeSettings().first()
    return buildUnits(
        series?.repository?.observeCheckInputs()?.first().orEmpty(),
        settings.followedCreators,
        settings.creatorAliases,
        data.savedSearches.observeSavedSearches().first(),
        data.uiRestoreRepository.observeSavedSearchNewPosts().first(),
        alerts,
    )
}

internal fun TheoriaAppContainer.observeUnits(): Flow<LiveUnits> = combine(
    series?.repository?.observeCheckInputs() ?: flowOf(emptyList()),
    data.settingsRepository.observeSettings().map { it.followedCreators to it.creatorAliases }.distinctUntilChanged(),
    data.savedSearches.observeSavedSearches(),
    data.uiRestoreRepository.observeSavedSearchNewPosts(),
    data.unitAlerts.observe(),
) { inputs, (creators, aliases), searches, marks, alerts ->
    buildUnits(inputs, creators, aliases, searches, marks, alerts)
}

internal fun TheoriaAppContainer.observeUnitIds(): Flow<List<CheckedUnit>> = combine(
    series?.repository?.observeFollowedIds() ?: flowOf(emptyList()),
    data.settingsRepository.observeSettings().map { it.followedCreators to it.creatorAliases },
    data.savedSearches.observeSavedSearches(),
) { ids, (creators, aliases), searches -> unitIdsOf(ids, creators, aliases, searches) }
    .distinctUntilChangedBy { units -> units.syncKey() }

internal suspend fun TheoriaAppContainer.currentUnitIds(): List<CheckedUnit> {
    val settings = data.settingsRepository.observeSettings().first()
    return unitIdsOf(
        series?.repository?.observeFollowedIds()?.first().orEmpty(),
        settings.followedCreators,
        settings.creatorAliases,
        data.savedSearches.observeSavedSearches().first(),
    )
}

private fun unitIdsOf(ids: List<SeriesId>, creators: List<FollowedCreator>, aliases: List<List<CreatorProfile>>, searches: List<SavedSearchEntry>): List<CheckedUnit> {
    val placeholders = ids.map { SeriesCheckInput(it, "", 0, emptyList()) }
    val alerts = ids.associate { seriesUnitId(it) to UnitAlert(baselineAt = 0L) }
    return buildUnits(placeholders, creators, aliases, searches, SavedSearchNewPosts(), alerts).units
}

internal fun List<CheckedUnit>.syncKey(): List<Pair<CheckUnitId, List<String>>> = map { unit -> unit.id to unit.members.map { it.key } }
