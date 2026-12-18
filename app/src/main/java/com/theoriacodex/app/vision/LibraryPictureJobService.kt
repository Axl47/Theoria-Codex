package com.theoriacodex.app.vision

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.Context
import com.theoriacodex.app.AppJob
import com.theoriacodex.app.AppJobPolicy
import com.theoriacodex.app.AppJobRunner
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.data.repository.PREVIEW_RETRY_MS
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.combine

internal enum class LibraryJob(private val job: AppJob) {
    PICTURES(AppJob.LIBRARY_PICTURES),

    FRAMES(AppJob.LIBRARY_FRAMES),
    ;

    val running = AtomicBoolean(false)
    val requested = AtomicBoolean(false)

    fun schedule(context: Context) {
        requested.set(true)
        if (running.get()) return
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(job.id) != null) return
        scheduler.schedule(waiting(job, context).setRequiresDeviceIdle(this == FRAMES).build())
    }

    companion object {
        fun retryPictures(context: Context, wait: Long?) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val retry = AppJob.LIBRARY_PICTURE_RETRY
            if (wait == null) return scheduler.cancel(retry.id)
            scheduler.schedule(waiting(retry, context).setMinimumLatency(wait.coerceAtLeast(MIN_RETRY_WAIT_MS)).build())
        }

        private fun waiting(job: AppJob, context: Context) = job.builder(context)
            .setRequiresCharging(true)
            .setRequiresBatteryNotLow(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setPersisted(true)
    }
}

internal suspend fun indexPictures(
    now: () -> Long,
    index: suspend () -> Boolean,
    resting: suspend (Long) -> Long?,
    retry: (Long?) -> Unit,
): Boolean {
    val started = now()
    val indexed = runCatchingExceptionsPreservingCancellation { index() }
    val wait = runCatchingExceptionsPreservingCancellation { resting(started) }
        .onFailure { Diagnostics.report("similarity", "Failed Library previews could not be checked", it) }
    val fallback = PREVIEW_RETRY_MS.takeUnless { indexed.isSuccess && wait.isSuccess }
    retry(listOfNotNull(wait.getOrNull(), fallback).minOrNull())
    return indexed.getOrThrow()
}

private const val MIN_RETRY_WAIT_MS = 15 * 60 * 1000L

internal class LibraryJobPolicy(private val job: LibraryJob, private val failure: String) : AppJobPolicy<Boolean> {
    override val area = "similarity"

    override fun failureMessage(error: Throwable) = failure

    override fun onEnded() = job.running.set(false)

    override fun afterSuccess(result: Boolean) = result || requestedMeanwhile()

    override fun afterFailure(error: Throwable) = requestedMeanwhile()

    override fun afterStop(stopReason: Int) = true

    private fun requestedMeanwhile() = job.requested.getAndSet(false)
}

abstract class LibraryJobService internal constructor(private val job: LibraryJob, failure: String) : JobService() {
    private val runner = AppJobRunner(::jobFinished)
    private val policy = LibraryJobPolicy(job, failure)

    protected abstract suspend fun work(pictures: AppPictures): Boolean

    override fun onStartJob(params: JobParameters): Boolean {
        job.running.set(true)
        job.requested.set(false)
        runner.start(params, policy) {
            (application as TheoriaAppContainerOwner).awaitAppContainer().pictures?.let { work(it) } ?: false
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job.running.set(false)
        return runner.stop(params)
    }

    override fun onDestroy() {
        runner.close()
        super.onDestroy()
    }
}

class LibraryPictureJobService : LibraryJobService(LibraryJob.PICTURES, "The Library's pictures could not be indexed") {
    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId != AppJob.LIBRARY_PICTURE_RETRY.id) return super.onStartJob(params)
        LibraryJob.PICTURES.schedule(this)
        return false
    }

    override suspend fun work(pictures: AppPictures): Boolean =
        indexPictures(System::currentTimeMillis, pictures::indexLibrary, pictures::previewRetryWait) { LibraryJob.retryPictures(this, it) }
            .also { LibraryJob.FRAMES.schedule(this) }
}

class LibraryFrameJobService : LibraryJobService(LibraryJob.FRAMES, "The Library's video frames could not be read") {
    override suspend fun work(pictures: AppPictures): Boolean = pictures.readFrames()
}

internal suspend fun keepLibraryPicturesScheduled(context: Context, pictures: AppPictures) {
    val ready = combine(pictures.model.ready, pictures.descriptionModel.ready, ::Pair)
    combine(ready, pictures.libraryChanges) { _, _ -> }
        .collect { LibraryJob.entries.forEach { it.schedule(context) } }
}
