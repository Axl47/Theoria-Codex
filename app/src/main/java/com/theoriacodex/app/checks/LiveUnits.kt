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
    searches: List<SavedSearchEntry>,
    marks: SavedSearchNewPosts,
    alerts: Map<CheckUnitId, UnitAlert>,
): LiveUnits = LiveUnits(
    seriesUnits(inputs, alerts) + creatorUnits(creators, emptyList()) + searchUnits(searches, marks.marks),
    inputs.associateBy { seriesUnitId(it.id) },
    creators.associate { CheckUnitId("creator:${it.membershipId}") to it.unannouncedPostIds.toSet() } +
        searches.associate { CheckUnitId("search:${it.id}") to marks.marks[it.id]?.unannouncedPostIds.orEmpty().toSet() },
    alerts,
)

internal suspend fun TheoriaAppContainer.liveUnits(alerts: Map<CheckUnitId, UnitAlert>): LiveUnits = buildUnits(
    series?.repository?.observeCheckInputs()?.first().orEmpty(),
    data.settingsRepository.observeSettings().first().followedCreators,
    data.savedSearches.observeSavedSearches().first(),
    data.uiRestoreRepository.observeSavedSearchNewPosts().first(),
    alerts,
)

internal fun TheoriaAppContainer.observeUnits(): Flow<LiveUnits> = combine(
    series?.repository?.observeCheckInputs() ?: flowOf(emptyList()),
    data.settingsRepository.observeSettings().map { it.followedCreators }.distinctUntilChanged(),
    data.savedSearches.observeSavedSearches(),
    data.uiRestoreRepository.observeSavedSearchNewPosts(),
    data.unitAlerts.observe(),
) { inputs, creators, searches, marks, alerts ->
    buildUnits(inputs, creators, searches, marks, alerts)
}

internal fun TheoriaAppContainer.observeUnitIds(): Flow<List<CheckedUnit>> = combine(
    series?.repository?.observeFollowedIds() ?: flowOf(emptyList()),
    data.settingsRepository.observeSettings().map { it.followedCreators },
    data.savedSearches.observeSavedSearches(),
) { ids, creators, searches ->
    val placeholders = ids.map { SeriesCheckInput(it, "", 0, emptyList()) }
    val alerts = ids.associate { seriesUnitId(it) to UnitAlert(baselineAt = 0L) }
    buildUnits(placeholders, creators, searches, SavedSearchNewPosts(), alerts).units
}.distinctUntilChangedBy { units -> units.map { it.id } }
