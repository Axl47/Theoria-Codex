package com.theoriacodex.app.checks

import android.content.Context
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.data.repository.CheckLanes
import com.theoriacodex.data.repository.CreatorChecks
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.newPostsCheckDue
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.SeriesId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val RUN_BUDGET = 8.minutes

internal suspend fun runBackgroundChecks(context: Context, container: TheoriaAppContainer, runEvery: Duration) {
    val pass = AnnouncePass(context, container)
    val alerts = container.data.unitAlerts
    val started = System.currentTimeMillis()
    alerts.sync(started) { container.liveUnits(alerts.observe().first()).units }
    pass.run(started)
    container.awaitSources()
    val skipped = skippedUnits(container, started)
    withTimeoutOrNull(RUN_BUDGET) {
        coroutineScope {
            launch { stage("series") { checkSeries(container, runEvery, skipped, started) } }
            launch { stage("creators") { checkCreators(container, started, skipped.members) } }
            launch { stage("searches") { checkSearches(container, started, skipped.members) } }
        }
    }
    val finished = System.currentTimeMillis()
    pass.run(finished)
}

private suspend fun stage(name: String, block: suspend () -> Unit) {
    runCatchingExceptionsPreservingCancellation { block() }
        .onFailure { Diagnostics.report("checks", "The background check of $name failed", it) }
}

private suspend fun checkSeries(container: TheoriaAppContainer, runEvery: Duration, skipped: Skipped, now: Long) {
    val series = container.series ?: return
    val timer = TimeSource.Monotonic.markNow()
    val checkedAt = skipped.series.associateWith { series.repository.series(it)?.checkedAtEpochMs }
    val eligible = eligibleSeries(series.repository.observeFollowedIds().first(), checkedAt, now)
    val check = series.checkFollowed(runEvery, only = eligible)
    Diagnostics.report(
        "series",
        "Checked ${check.checked} followed series in ${timer.elapsedNow().inWholeSeconds} s, " +
            "${check.notDue} not due: ${check.updates.size} with new chapters or episodes, ${check.failed} failed",
    )
}

internal fun eligibleSeries(followed: List<SeriesId>, skippedCheckedAt: Map<SeriesId, Long?>, now: Long): Set<SeriesId> =
    followed.filterTo(HashSet()) { id -> id !in skippedCheckedAt || UnitAlertRules.skippedCheckDue(skippedCheckedAt[id], now) }

private class Skipped(val members: Set<String>, val series: Set<SeriesId>)

private suspend fun skippedUnits(container: TheoriaAppContainer, now: Long): Skipped {
    val alerts = container.data.unitAlerts.observe().first()
    val live = container.liveUnits(alerts)
    val skipped = live.units.filter { UnitAlertRules.skipped(it, alerts[it.id], now) }
    return Skipped(
        skipped.flatMapTo(HashSet()) { unit -> unit.members.map { it.key } },
        skipped.mapNotNullTo(HashSet()) { live.series[it.id]?.id },
    )
}

internal fun creatorCheckDue(follow: FollowedCreator, skipped: Set<String>, now: Long): Boolean {
    val lastTried = listOfNotNull(follow.checkedAtEpochMs, follow.attemptedAtEpochMs).maxOrNull()
    return newPostsCheckDue(listOf(follow.checkedAtEpochMs, follow.attemptedAtEpochMs), now) &&
        (follow.membershipId !in skipped || UnitAlertRules.skippedCheckDue(lastTried, now))
}

private suspend fun checkCreators(container: TheoriaAppContainer, now: Long, skipped: Set<String>) {
    val checks = CreatorChecks(CreatorFollowsRepository(container.data.settingsRepository), container.sources.registry)
    checks.run(
        now,
        due = { follow -> creatorCheckDue(follow, skipped, now) },
        lanes = CheckLanes(perSource = 1),
    )
}

private suspend fun checkSearches(container: TheoriaAppContainer, now: Long, skipped: Set<String>) {
    val marks = container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks
    savedSearchChecker(container, listingOnly = true).checkIfStale(now) { entry ->
        entry.id !in skipped || UnitAlertRules.skippedCheckDue(marks[entry.id]?.checkedAtEpochMs, now)
    }
}
