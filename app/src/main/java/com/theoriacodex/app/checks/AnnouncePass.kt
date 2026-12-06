package com.theoriacodex.app.checks

import android.content.Context
import android.app.NotificationManager
import com.theoriacodex.app.di.TheoriaAppContainer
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
        var seriesInputs: Map<CheckUnitId, SeriesCheckInput> = emptyMap()
        var seenAlerts: Map<CheckUnitId, UnitAlert> = emptyMap()
        alerts.announce(
            now,
            live = { current ->
                seenAlerts = current
                unitsOf(current).also { seriesInputs = it.series }.units
            },
            post = { units -> post(units, seriesInputs, seenAlerts) },
            consume = ::consume,
        )
        reconcileSkipped(now)
    }

    private suspend fun post(
        units: List<CheckedUnit>,
        seriesInputs: Map<CheckUnitId, SeriesCheckInput>,
        alerts: Map<CheckUnitId, UnitAlert>,
    ): Set<CheckUnitId> {
        val (series, posts) = units.partition { it.kind == CheckUnitKind.SERIES }
        val credited = HashSet<CheckUnitId>()
        if (series.isNotEmpty()) {
            val updates = series.sortedWith(compareByDescending<CheckedUnit> { it.comeback }.thenBy { it.unannouncedThrough }).mapNotNull { unit ->
                val input = seriesInputs[unit.id] ?: return@mapNotNull null
                val after = maxOf(alerts[unit.id]?.baselineAt ?: 0L, alerts[unit.id]?.announcedAt ?: 0L)
                val repository = seriesRepository ?: return@mapNotNull null
                val stored = repository.series(input.id)?.series ?: return@mapNotNull null
                val entries = repository.entries(input.id).filter { it.sourceOrder >= 0 && !it.read && it.firstSeenAtEpochMs > after }.map { it.entry }
                SeriesUpdate(stored, entries).takeIf { entries.isNotEmpty() }
            }
            val ids = notifySeriesUpdates(context, updates)
            credited += series.filter { unit -> seriesInputs[unit.id]?.id in ids }.map { it.id }
        }
        if (posts.isNotEmpty()) credited += postNewPosts(context, posts)
        return credited
    }

    private suspend fun consume(units: List<CheckedUnit>) {
        val creators = units.filter { it.kind == CheckUnitKind.CREATOR }
        if (creators.isNotEmpty()) {
            val through = creators.flatMap { unit -> unit.members.map { it.key to (unit.unannouncedThrough ?: Long.MAX_VALUE) } }.toMap()
            CreatorFollowsRepository(settings).markAnnounced(through)
        }
        val searches = units.filter { it.kind == CheckUnitKind.SEARCH }.associate { it.members.single().key to (it.unannouncedThrough ?: Long.MAX_VALUE) }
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
        when {
            members.isEmpty() -> cancelSkipped(context)
            fresh.isNotEmpty() || (skippedShowing(context) && skippedShownCount(context) != members.size) -> {
                fresh.filter { it.kind == CheckUnitKind.SERIES }.forEach { manager.cancel(it.members.single().key, SERIES_NOTIFICATION_ID) }
                postSkipped(context, members)
            }
        }
        alerts.setListed(members.mapTo(HashSet()) { it.id })
    }
}
