package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.SeriesArrival
import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.seriesKind

data class SeriesCheckFacts(
    val id: SeriesId,
    val title: String,
    val checkedAtEpochMs: Long?,
    val attemptedAtEpochMs: Long?,
    val entries: List<EntryFacts>,
)

data class EntryFacts(
    val number: Float?,
    val group: String?,
    val uploadedAtEpochMs: Long?,
    val firstSeenAtEpochMs: Long,
    val read: Boolean,
    val listed: Boolean,
)

fun SeriesCheckFacts.unitInput(): SeriesCheckInput = SeriesCheckInput(
    id,
    title,
    entries.count { it.read },
    entries.map { SeriesArrival(it.firstSeenAtEpochMs, it.read || !it.listed) },
)

internal fun SeriesCheckFacts.releaseHistory(): ReleaseHistory? = entries.releaseHistory(id.source.seriesKind)

internal suspend fun SeriesRepository.checkFactsOf(series: Series, stored: StoredSeries?): SeriesCheckFacts = SeriesCheckFacts(
    series.id,
    series.title,
    stored?.checkedAtEpochMs,
    stored?.attemptedAtEpochMs,
    entries(series.id).map { EntryFacts(it.entry.number, it.entry.translatorGroup, it.entry.uploadedAtEpochMs, it.firstSeenAtEpochMs, it.read, it.sourceOrder >= 0) },
)
