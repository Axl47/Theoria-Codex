package com.theoriacodex.app.series

import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.Context
import android.net.ConnectivityManager
import com.theoriacodex.app.AppJob
import com.theoriacodex.app.AppJobPolicy
import com.theoriacodex.app.AppJobRunner
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.app.applock.postPrivately
import com.theoriacodex.app.media.appLockEnabled
import com.theoriacodex.data.repository.CacheSettings
import com.theoriacodex.data.repository.DownloadScheduler
import com.theoriacodex.data.repository.DrainProgress
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class SeriesDownloadScheduler(
    private val context: Context,
    private val downloadSettings: suspend () -> CacheSettings,
) : DownloadScheduler {
    private val scheduler get() = context.getSystemService(JobScheduler::class.java)

    override suspend fun schedule(automatic: Boolean) {
        if (automatic) {
            val automaticJob = AppJob.AUTOMATIC_DOWNLOAD.builder(context).setPersisted(true)
            scheduler.schedule(automaticJob.setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build())
            return
        }
        val settings = downloadSettings()
        val network = when {
            !settings.downloadsOverMetered -> JobInfo.NETWORK_TYPE_UNMETERED
            !settings.downloadsOverRoaming -> JobInfo.NETWORK_TYPE_NOT_ROAMING
            else -> JobInfo.NETWORK_TYPE_ANY
        }
        val userInitiated = AppJob.USER_DOWNLOAD.builder(context).setPersisted(true).setRequiredNetworkType(network)
        val scheduled = try {
            scheduler.schedule(userInitiated.setUserInitiated(true).build())
        } catch (_: IllegalArgumentException) {
            JobScheduler.RESULT_FAILURE
        }
        if (scheduled != JobScheduler.RESULT_SUCCESS) scheduler.schedule(userInitiated.setUserInitiated(false).build())
    }

    override suspend fun ensureScheduled(automatic: Boolean) {
        if (scheduler.getPendingJob(if (automatic) AppJob.AUTOMATIC_DOWNLOAD.id else AppJob.USER_DOWNLOAD.id) == null) schedule(automatic)
    }
}

internal class SeriesDownloadPolicy(
    private val automatic: Boolean,
    private val hideProgress: () -> Unit,
    private val clearWaiting: () -> Unit,
) : AppJobPolicy<Boolean> {
    override val area = "series"

    suspend fun drain(metered: () -> Boolean, queue: suspend () -> Boolean): Boolean = (automatic && metered()) || queue()

    override fun failureMessage(error: Throwable) = if (error is IOException) "Chapter downloads paused" else "Chapter downloads stopped"

    override fun onEnded() = hideProgress()

    override fun afterSuccess(result: Boolean) = result

    override fun afterFailure(error: Throwable): Boolean {
        clearWaiting()
        return error is IOException
    }

    override fun afterStop(stopReason: Int) = stopReason != JobParameters.STOP_REASON_USER
}

class SeriesDownloadJobService : JobService() {
    private val runner = AppJobRunner(::jobFinished)
    private val userProgress = ConcurrentHashMap<Int, Pair<JobParameters, DrainProgress>>()

    override fun onStartJob(params: JobParameters): Boolean {
        active.add(this)
        showProgress(params, downloadStartingNotification(this))
        val policy = SeriesDownloadPolicy(
            automatic = params.automatic,
            hideProgress = { hideOrdinaryProgress(params) },
            clearWaiting = { clearDownloadsWaiting(this, params.automatic) },
        )
        runner.start(params, policy) {
            try {
                policy.drain(metered = { getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered }) { drain(params) }
            } finally {
                forgetProgress(params)
            }
        }
        return true
    }

    private suspend fun drain(params: JobParameters): Boolean {
        val automatic = params.automatic
        val series = (application as TheoriaAppContainerOwner).awaitAppContainer().series ?: return false
        val result = series.downloads.drain(automatic) { progress -> showProgress(params, progress) }
        if (result.failed.isNotEmpty()) {
            postPrivately(this, null, DOWNLOADS_FAILED_NOTIFICATION_ID) { notifyDownloadsFailed(this, result.failed, result.noSpace, it) }
        }
        val shared = result.waiting.map { it.series }.distinct().singleOrNull()?.let { series.repository.series(it)?.series }
        postPrivately(this, laneTag(automatic), DOWNLOADS_WAITING_NOTIFICATION_ID) {
            showDownloadsWaiting(this, automatic, result.waiting.size, shared, it)
        }
        return result.retry
    }

    private fun forgetProgress(params: JobParameters) {
        userProgress.computeIfPresent(params.jobId) { _, record -> record.takeUnless { it.first === params } }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        forgetProgress(params)
        return runner.stop(params).also { hideOrdinaryProgress(params) }
    }

    private fun hideOrdinaryProgress(params: JobParameters) {
        if (!params.isUserInitiatedJob) cancelDownloadProgress(this)
    }

    override fun onNetworkChanged(params: JobParameters) = Unit

    override fun onDestroy() {
        active.remove(this)
        userProgress.clear()
        runner.close()
        super.onDestroy()
    }

    private fun showProgress(params: JobParameters, notification: Notification) {
        if (params.isUserInitiatedJob) {
            setNotification(params, DOWNLOAD_PROGRESS_NOTIFICATION_ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
        } else {
            postDownloadProgress(this, notification)
        }
    }

    private suspend fun showProgress(params: JobParameters, progress: DrainProgress) {
        if (params.isUserInitiatedJob) {
            userProgress[params.jobId] = params to progress
            val locked = appLockEnabled(this)
            try {
                setNotification(params, DOWNLOAD_PROGRESS_NOTIFICATION_ID, downloadProgressNotification(this, progress, locked), JOB_END_NOTIFICATION_POLICY_REMOVE)
            } finally {
                if (!locked) {
                    withContext(NonCancellable) {
                        if (appLockEnabled(this@SeriesDownloadJobService)) {
                            redactUserProgress()
                        }
                    }
                }
            }
        } else {
            postPrivately(this, null, DOWNLOAD_PROGRESS_NOTIFICATION_ID) { locked ->
                postDownloadProgress(this, downloadProgressNotification(this, progress, locked))
            }
        }
    }

    private fun redactUserProgress() {
        userProgress.values.forEach { (params, progress) ->
            runCatching {
                setNotification(
                    params,
                    DOWNLOAD_PROGRESS_NOTIFICATION_ID,
                    downloadProgressNotification(this, progress, true),
                    JOB_END_NOTIFICATION_POLICY_REMOVE,
                )
            }
        }
    }

    companion object {
        private val active = CopyOnWriteArraySet<SeriesDownloadJobService>()

        internal fun redactActiveProgress() {
            active.forEach { it.redactUserProgress() }
        }
    }
}

private val JobParameters.automatic get() = jobId == AppJob.AUTOMATIC_DOWNLOAD.id
