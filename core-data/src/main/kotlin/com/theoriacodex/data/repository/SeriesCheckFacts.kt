package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.SeriesArrival
import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind
import kotlin.time.Duration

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
    val season: String? = null,
)

fun SeriesCheckFacts.unitInput(): SeriesCheckInput {
    val (listed, delisted) = entries.partition(EntryFacts::listed)
    val copies = if (id.source.seriesKind == SeriesKind.MANGA) {
        listed.copiesKnown(delisted.sortedBy(EntryFacts::firstSeenAtEpochMs), EntryFacts::number, EntryFacts::group)
    } else {
        emptyMap()
    }
    val carried = listed.mapNotNullTo(HashSet()) { it.release }
    return SeriesCheckInput(
        id,
        title,
        listed.count { it.read } + delisted.count { it.read && it.release !in carried },
        listed.chapters(copies, EntryFacts::number).map { chapter -> SeriesArrival(chapter.minOf { it.firstSeenAtEpochMs }, chapter.any { it.read }) } +
            delisted.map { SeriesArrival(it.firstSeenAtEpochMs, read = true) },
    )
}

private val EntryFacts.release: Release? get() = number?.let { Release(it, group, season) }

internal fun SeriesCheckFacts.releaseHistory(): ReleaseHistory? = entries.releaseHistory(id.source.seriesKind)

internal fun SeriesCheckFacts.verdict(skipped: Boolean, runEvery: Duration?, now: Long): CheckVerdict =
    checkVerdict(checkedAtEpochMs, listOfNotNull(checkedAtEpochMs, attemptedAtEpochMs).maxOrNull(), skipped, runEvery, now) { releaseHistory() }

internal suspend fun SeriesRepository.checkFactsOf(series: Series, stored: StoredSeries?): SeriesCheckFacts = SeriesCheckFacts(
    series.id,
    series.title,
    stored?.checkedAtEpochMs,
    stored?.attemptedAtEpochMs,
    entries(series.id).map { EntryFacts(it.entry.number, it.entry.translatorGroup, it.entry.uploadedAtEpochMs, it.firstSeenAtEpochMs, it.read, it.sourceOrder >= 0, it.entry.season) },
)
