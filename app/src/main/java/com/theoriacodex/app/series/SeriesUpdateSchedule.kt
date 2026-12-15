package com.theoriacodex.app.series

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import com.theoriacodex.app.AppJob
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.series.ExtensionRepos
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal fun anythingToCheck(
    anySeries: Flow<Boolean>,
    settings: Flow<AppSettings>,
    searches: Flow<List<SavedSearchEntry>>,
    anyExtensions: Flow<Boolean>,
): Flow<Boolean> = combine(anySeries, settings, searches, anyExtensions) { series, current, saved, extensions ->
    series || current.followedCreators.isNotEmpty() || saved.isNotEmpty() || extensions
}.distinctUntilChanged()

internal fun anyExtensionsToRefresh(repos: ExtensionRepos, changed: Flow<*>): Flow<Boolean> =
    changed.map { runCatchingPreservingCancellation { repos.tracksUpdates() }.getOrDefault(true) }.distinctUntilChanged()

internal suspend fun keepSeriesUpdatesScheduled(context: Context, anyFollowed: Flow<Boolean>, settings: Flow<AppSettings>) {
    combine(anyFollowed, settings) { followed, current -> current.seriesUpdateInterval.hours.takeIf { followed } }
        .distinctUntilChanged()
        .collect { hours -> scheduleSeriesUpdates(context, hours) }
}

internal fun scheduleSeriesUpdates(context: Context, intervalHours: Int?) {
    val scheduler = context.getSystemService(JobScheduler::class.java)
    if (intervalHours == null) return scheduler.cancel(AppJob.SERIES_UPDATE.id)
    val period = intervalHours.hours.inWholeMilliseconds
    val pending = scheduler.getPendingJob(AppJob.SERIES_UPDATE.id)
    if (pending?.intervalMillis == period && pending.isRequireBatteryNotLow) return
    scheduler.schedule(
        AppJob.SERIES_UPDATE.builder(context)
            .setPeriodic(period)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setRequiresBatteryNotLow(true)
            .setPersisted(true)
            .build(),
    )
}
