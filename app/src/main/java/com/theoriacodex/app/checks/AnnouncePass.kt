package com.theoriacodex.app.checks

import android.content.Context
import android.app.NotificationManager
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.series.MAX_SERIES_NOTIFICATIONS_PER_PASS
import com.theoriacodex.app.series.SERIES_NOTIFICATION_ID
import com.theoriacodex.app.series.notifySeriesUpdates
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.data.checks.CheckedUnit
import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.checks.UnitAlerts
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.UiRestoreRepository
import com.theoriacodex.data.repository.readingChapters
import kotlinx.coroutines.flow.first

internal class AnnouncePass(
    private val context: Context,
    private val alerts: UnitAlerts,
    private val unitsOf: suspend (Map<CheckUnitId, UnitAlert>) -> LiveUnits,
    private val seriesRepository: SeriesRepository?,
    private val settings: SettingsRepository,
    private val uiRestore: UiRestoreRepository,
) {
    constructor(context: Context, container: TheoriaAppContainer) : this(
        context,
        container.data.unitAlerts,
        { container.liveUnits(it) },
        container.series?.repository,
        container.data.settingsRepository,
        container.data.uiRestoreRepository,
    )

    suspend fun run(now: Long) {
        var live = LiveUnits(emptyList(), emptyMap())
        var seenAlerts: Map<CheckUnitId, UnitAlert> = emptyMap()
        alerts.announce(
            now,
            live = { current ->
                seenAlerts = current
                unitsOf(current).also { live = it }.units
            },
            post = { units -> post(units, live, seenAlerts, now) },
            consume = { units -> consume(units, live.pending) },
        )
        reconcileSkipped(now)
    }

    private suspend fun post(
        units: List<CheckedUnit>,
        live: LiveUnits,
        alerts: Map<CheckUnitId, UnitAlert>,
        now: Long,
    ): Set<CheckUnitId> {
        val seriesInputs = live.series
        val (series, posts) = units.partition { it.kind == CheckUnitKind.SERIES }
        val credited = HashSet<CheckUnitId>()
        if (series.isNotEmpty()) {
            val updates = series.sortedWith(compareByDescending<CheckedUnit> { it.comeback }.thenBy { it.unannouncedThrough }).take(MAX_SERIES_NOTIFICATIONS_PER_PASS).mapNotNull { unit ->
                val input = seriesInputs[unit.id] ?: return@mapNotNull null
                val after = maxOf(alerts[unit.id]?.baselineAt ?: 0L, alerts[unit.id]?.announcedAt ?: 0L)
                val through = unit.unannouncedThrough ?: Long.MAX_VALUE
                val repository = seriesRepository ?: return@mapNotNull null
                val stored = repository.series(input.id) ?: return@mapNotNull null
                val entries = repository.entries(input.id).readingChapters(stored).asReversed()
                    .filter { chapter -> chapter.entry.sourceOrder >= 0 && !chapter.done && chapter.copies.minOf { it.firstSeenAtEpochMs } in (after + 1)..through }.map { it.entry.entry }
                SeriesUpdate(stored.series, entries).takeIf { entries.isNotEmpty() }
            }
            val ids = notifySeriesUpdates(context, updates)
            credited += series.filter { unit -> seriesInputs[unit.id]?.id in ids }.map { it.id }
        }
        if (posts.isNotEmpty()) {
            val thisPass = posts.mapTo(HashSet()) { it.id }
            val carried = live.units.filter { unit ->
                unit.kind != CheckUnitKind.SERIES && unit.id !in thisPass && unit.unread > 0 &&
                    UnitAlertRules.effective(alerts[unit.id], unit.witness).pending > 0 && !UnitAlertRules.skipped(unit, alerts[unit.id], now)
            }
            credited += postNewPosts(context, posts, carried)
        }
        return credited
    }

    private suspend fun consume(units: List<CheckedUnit>, pending: Map<CheckUnitId, Set<String>>) {
        val creators = units.filter { it.kind == CheckUnitKind.CREATOR }.flatMap { it.members }
            .associate { it.key to pending[CheckUnitId("creator:${it.key}")].orEmpty() }
        if (creators.isNotEmpty()) CreatorFollowsRepository(settings).markAnnounced(creators)
        val searches = units.filter { it.kind == CheckUnitKind.SEARCH }
            .associate { it.members.single().key to pending[CheckUnitId("search:${it.members.single().key}")].orEmpty() }
        if (searches.isNotEmpty()) {
            uiRestore.updateSavedSearchNewPosts { state ->
                state.copy(marks = state.marks.mapValues { (id, marks) -> searches[id]?.let(marks::announced) ?: marks })
            }
        }
    }

    suspend fun reconcileSkipped(now: Long) {
        val current = alerts.observe().first()
        val members = unitsOf(current).units.filter { UnitAlertRules.skipped(it, current[it.id], now) }
        val fresh = members.filter { current[it.id]?.listed != true }
        val manager = context.getSystemService(NotificationManager::class.java)
        var posted = false
        when {
            members.isEmpty() -> cancelSkipped(context)
            fresh.isNotEmpty() || (skippedShowing(context) && skippedShownCount(context)?.let { it != members.size } == true) -> {
                posted = postSkipped(context, members)
                if (posted) fresh.filter { it.kind == CheckUnitKind.SERIES }.forEach { manager.cancel(it.members.single().key, SERIES_NOTIFICATION_ID) }
            }
        }
        alerts.setListed(members.filter { posted || current[it.id]?.listed == true }.mapTo(HashSet()) { it.id })
    }
}
