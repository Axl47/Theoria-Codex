package com.theoriacodex.app.checks

import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.seriesUnitId
import com.theoriacodex.domain.series.SeriesId

internal suspend fun DataDependencies.engageSeries(id: SeriesId) = unitAlerts.engage(seriesUnitId(id))

internal suspend fun DataDependencies.engageSearch(id: String) = unitAlerts.engage(searchUnitId(id))

internal suspend fun DataDependencies.resetSearch(id: String) = unitAlerts.reset(listOf(searchUnitId(id)))

private fun searchUnitId(id: String) = CheckUnitId("search:$id")
