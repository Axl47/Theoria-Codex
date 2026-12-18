package com.theoriacodex.app.series

import android.app.job.JobParameters
import android.app.job.JobService
import android.net.ConnectivityManager
import com.theoriacodex.app.AppJobPolicy
import com.theoriacodex.app.AppJobRunner
import com.theoriacodex.app.checks.runBackgroundChecks
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.ExtensionRepos
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.first

class SeriesUpdateJobService : JobService() {
    private val runner = AppJobRunner(::jobFinished)

    override fun onStartJob(params: JobParameters): Boolean {
        runner.start(params, SeriesUpdatePolicy) {
            val container = (application as TheoriaAppContainerOwner).awaitAppContainer()
            val runEvery = container.data.settingsRepository.observeSettings().first().backgroundCheckEvery { getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered }
            if (runEvery != null) {
                runBackgroundChecks(this, container, runEvery)
                container.series?.repos?.let { refreshExtensionHealth(it, isMediaNetworkMetered()) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = runner.stop(params)

    override fun onDestroy() {
        runner.close()
        super.onDestroy()
    }
}

internal fun AppSettings.backgroundCheckEvery(metered: () -> Boolean): Duration? =
    seriesUpdateInterval.hours?.hours?.takeUnless { checkUpdatesOnWifiOnly && metered() }

internal object SeriesUpdatePolicy : AppJobPolicy<Unit> {
    override val area = "series"

    override fun failureMessage(error: Throwable) = "The check for new chapters and episodes failed"

    override fun afterSuccess(result: Unit) = false

    override fun afterFailure(error: Throwable) = false

    override fun afterStop(stopReason: Int) = false
}

internal suspend fun refreshExtensionHealth(repos: ExtensionRepos, metered: Boolean) {
    runCatchingExceptionsPreservingCancellation { repos.refreshIfStale(metered) }
        .onSuccess { problems ->
            problems.forEach { (repo, problem) -> Diagnostics.report("extensions", "Reading extension updates from $repo failed: $problem") }
        }
        .onFailure { error -> Diagnostics.report("extensions", "Refreshing extension updates failed", error) }
}
