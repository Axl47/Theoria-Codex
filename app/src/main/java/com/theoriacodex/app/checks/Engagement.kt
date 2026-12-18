package com.theoriacodex.app.checks

import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.data.checks.searchUnitId
import com.theoriacodex.data.checks.seriesUnitId
import com.theoriacodex.domain.series.SeriesId

internal suspend fun DataDependencies.engageSeries(id: SeriesId) = unitAlerts.engage(seriesUnitId(id))

internal suspend fun DataDependencies.engageSearch(id: String) = unitAlerts.engage(searchUnitId(id))

