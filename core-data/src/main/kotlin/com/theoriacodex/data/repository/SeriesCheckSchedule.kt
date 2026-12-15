package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.domain.series.SeriesKind
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

val SERIES_CHECK_CEILING: Duration = 2.days

internal const val CHECKS_PER_RELEASE_GAP = 24

private const val RECENT_RELEASES = 10

private const val FEWEST_RELEASES = 3

internal data class ReleaseHistory(val uploads: List<Long>, val firstListedAt: Long, val lastFoundAt: Long)

internal fun List<EntryFacts>.releaseHistory(kind: SeriesKind): ReleaseHistory? {
    val listed = filter(EntryFacts::listed).ifEmpty { return null }
    val copies = if (kind == SeriesKind.MANGA) listed.copyGroups(EntryFacts::number, EntryFacts::group).values else emptyList()
    val single = listed - copies.flatten().toSet()
    val uploads = copies.mapNotNull { rows -> rows.mapNotNull { it.uploadedAtEpochMs }.minOrNull() } +
        single.mapNotNull { it.uploadedAtEpochMs }
    return ReleaseHistory(
        uploads.sortedDescending().take(RECENT_RELEASES),
        firstListedAt = listed.minOf { it.firstSeenAtEpochMs },
        lastFoundAt = listed.maxOf { it.firstSeenAtEpochMs },
    )
}

internal fun checkWait(history: ReleaseHistory, now: Long): Duration? {
    val releases = history.uploads
    if (releases.size < FEWEST_RELEASES) return null
    val gap = releases.zipWithNext(Long::minus).sorted().let { it[it.size / 2] }
    val lastFound = history.lastFoundAt.takeIf { it > history.firstListedAt } ?: Long.MIN_VALUE
    val quiet = now - maxOf(releases.first(), lastFound)
    return (maxOf(gap, quiet) / CHECKS_PER_RELEASE_GAP).milliseconds.coerceAtMost(SERIES_CHECK_CEILING)
}

internal inline fun isCheckDue(checkedAt: Long?, runEvery: Duration, now: Long, history: () -> ReleaseHistory?): Boolean {
    val elapsed = now - (checkedAt ?: return true)
    if (elapsed < 0 || elapsed.milliseconds + runEvery > SERIES_CHECK_CEILING) return true
    return elapsed.milliseconds + runEvery > (history()?.let { checkWait(it, now) } ?: return true)
}

internal enum class CheckVerdict { DUE, NOT_DUE, HELD_BACK }

internal inline fun checkVerdict(
    checkedAt: Long?,
    lastTried: Long?,
    skipped: Boolean,
    runEvery: Duration?,
    now: Long,
    history: () -> ReleaseHistory?,
): CheckVerdict = when {
    skipped && !UnitAlertRules.skippedCheckDue(lastTried, now) -> CheckVerdict.HELD_BACK
    runEvery == null || isCheckDue(checkedAt, runEvery, now, history) -> CheckVerdict.DUE
    else -> CheckVerdict.NOT_DUE
}
