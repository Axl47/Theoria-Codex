package com.theoriacodex.app.checks

import android.content.Context
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.data.repository.CheckLanes
import com.theoriacodex.data.repository.CreatorChecks
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.newPostsCheckDue
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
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
    alerts.sync(container.liveUnits(alerts.observe().first()).units, started)
    pass.run(started)
    container.awaitSources()
    val skippedMembers = skippedMembers(container, started)
    withTimeoutOrNull(RUN_BUDGET) {
        coroutineScope {
            launch { stage("series") { checkSeries(container, runEvery) } }
            launch { stage("creators") { checkCreators(container, started, skippedMembers) } }
            launch { stage("searches") { checkSearches(container, started, skippedMembers) } }
        }
    }
    val finished = System.currentTimeMillis()
    pass.run(finished)
    alerts.sync(container.liveUnits(alerts.observe().first()).units, finished)
}

private suspend fun stage(name: String, block: suspend () -> Unit) {
    runCatchingExceptionsPreservingCancellation { block() }
        .onFailure { Diagnostics.report("checks", "The background check of $name failed", it) }
}

private suspend fun checkSeries(container: TheoriaAppContainer, runEvery: Duration) {
    val series = container.series ?: return
    val timer = TimeSource.Monotonic.markNow()
    val check = series.checkFollowed(runEvery)
    Diagnostics.report(
        "series",
        "Checked ${check.checked} followed series in ${timer.elapsedNow().inWholeSeconds} s, " +
            "${check.notDue} not due: ${check.updates.size} with new chapters or episodes, ${check.failed} failed",
    )
}

private suspend fun skippedMembers(container: TheoriaAppContainer, now: Long): Set<String> {
    val alerts = container.data.unitAlerts.observe().first()
    return container.liveUnits(alerts).units
        .filter { UnitAlertRules.skipped(it, alerts[it.id], now) }
        .flatMapTo(HashSet()) { unit -> unit.members.map { it.key } }
}

private suspend fun checkCreators(container: TheoriaAppContainer, now: Long, skipped: Set<String>) {
    val checks = CreatorChecks(CreatorFollowsRepository(container.data.settingsRepository), container.sources.registry)
    checks.run(
        now,
        due = { follow ->
            newPostsCheckDue(listOf(follow.checkedAtEpochMs, follow.attemptedAtEpochMs), now) &&
                (follow.membershipId !in skipped || UnitAlertRules.skippedCheckDue(follow.checkedAtEpochMs, now))
        },
        lanes = CheckLanes(perSource = 1),
    )
}

private suspend fun checkSearches(container: TheoriaAppContainer, now: Long, skipped: Set<String>) {
    val marks = container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks
    savedSearchChecker(container, listingOnly = true).checkIfStale(now) { entry ->
        entry.id !in skipped || UnitAlertRules.skippedCheckDue(marks[entry.id]?.checkedAtEpochMs, now)
    }
}
