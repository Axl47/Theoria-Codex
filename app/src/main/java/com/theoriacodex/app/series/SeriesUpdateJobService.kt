package com.theoriacodex.app.series

import android.app.job.JobParameters
import android.app.job.JobService
import com.theoriacodex.app.checks.runBackgroundChecks
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.ExtensionRepos
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class SeriesUpdateJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var check: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        check = scope.launch {
            runCatchingExceptionsPreservingCancellation {
                val container = (application as TheoriaAppContainerOwner).awaitAppContainer()
                val runEvery = container.data.settingsRepository.observeSettings().first().seriesUpdateInterval.hours?.hours
                if (runEvery != null) {
                    runBackgroundChecks(this@SeriesUpdateJobService, container, runEvery)
                    container.series?.repos?.let { refreshExtensionHealth(it, isMediaNetworkMetered()) }
                }
            }.onFailure { error ->
                Diagnostics.report("series", "The check for new chapters and episodes failed", error)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        check?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

internal suspend fun refreshExtensionHealth(repos: ExtensionRepos, metered: Boolean) {
    runCatchingExceptionsPreservingCancellation { repos.refreshIfStale(metered) }
        .onSuccess { problems ->
            problems.forEach { (repo, problem) -> Diagnostics.report("extensions", "Reading extension updates from $repo failed: $problem") }
        }
        .onFailure { error -> Diagnostics.report("extensions", "Refreshing extension updates failed", error) }
}
