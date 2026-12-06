package com.theoriacodex.app.checks

import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.seriesUnitId
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.first

internal suspend fun DataDependencies.engageSeries(id: SeriesId) = unitAlerts.engage(seriesUnitId(id))

internal suspend fun DataDependencies.engageSearch(id: String) = unitAlerts.engage(searchUnitId(id))

internal suspend fun DataDependencies.resetSearch(id: String) = unitAlerts.reset(listOf(searchUnitId(id)))

internal suspend fun DataDependencies.engageCreator(creator: CreatorProfile) {
    val membership = settingsRepository.observeSettings().first().followedCreators
        .firstOrNull { it.creator.followKey() == creator.followKey() } ?: return
    unitAlerts.engage(CheckUnitId("creator:${membership.membershipId}"))
}

private fun searchUnitId(id: String) = CheckUnitId("search:$id")
