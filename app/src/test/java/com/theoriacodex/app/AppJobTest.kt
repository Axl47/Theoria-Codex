package com.theoriacodex.app

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.app.job.JobWorkItem
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.series.SeriesDownloadScheduler
import com.theoriacodex.app.vision.LibraryJob
import com.theoriacodex.app.vision.LibraryPictureJobService
import com.theoriacodex.app.vision.indexPictures
import com.theoriacodex.data.repository.PREVIEW_RETRY_MS
import com.theoriacodex.data.repository.CacheSettings
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(shadows = [PlainJobScheduler::class])
class AppJobTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scheduler = context.getSystemService(JobScheduler::class.java)

    @Test
    fun `every job has its own ID`() {
        val shared = AppJob.entries.groupBy { it.id }.filterValues { it.size > 1 }
        assertEquals(emptyMap<Int, List<AppJob>>(), shared)
    }

    @Test
    fun `scheduling every background lane leaves each one pending beside the others`() = runTest {
        val downloads = SeriesDownloadScheduler(context) { CacheSettings() }
        downloads.schedule(automatic = false)
        downloads.schedule(automatic = true)
        LibraryJob.PICTURES.schedule(context)
        LibraryJob.FRAMES.schedule(context)

        val lanes = listOf(AppJob.USER_DOWNLOAD, AppJob.AUTOMATIC_DOWNLOAD, AppJob.LIBRARY_PICTURES, AppJob.LIBRARY_FRAMES)
        assertEquals(lanes.map { it.id }.toSet(), scheduler.allPendingJobs.map { it.id }.toSet())
        assertTrue(scheduler.getPendingJob(AppJob.USER_DOWNLOAD.id)!!.isUserInitiated)
    }

    @Test
    fun `both Library picture passes wait for a charger, a battery that is not low and an unmetered network, and the frame pass also for an idle device (ADR 0094)`() = runTest {
        LibraryJob.PICTURES.schedule(context)
        LibraryJob.FRAMES.schedule(context)

        val pictures = scheduler.getPendingJob(AppJob.LIBRARY_PICTURES.id)!!
        val frames = scheduler.getPendingJob(AppJob.LIBRARY_FRAMES.id)!!
        for (job in listOf(pictures, frames)) {
            assertEquals(listOf(true, true, JobInfo.NETWORK_TYPE_UNMETERED), listOf(job.isRequireCharging, job.isRequireBatteryNotLow, job.networkType))
        }
        assertEquals(false to true, pictures.isRequireDeviceIdle to frames.isRequireDeviceIdle)
    }

    @Test
    fun `a failed Library preview wakes the picture pass when it may be tried again, under the same conditions, and the wakeup only asks for the pass (ADR 0094)`() {
        LibraryJob.retryPictures(context, 6.hours.inWholeMilliseconds)
        val retry = scheduler.getPendingJob(AppJob.LIBRARY_PICTURE_RETRY.id)!!
        assertEquals(6.hours.inWholeMilliseconds, retry.minLatencyMillis)
        assertEquals(listOf(true, true, JobInfo.NETWORK_TYPE_UNMETERED, true),
            listOf(retry.isRequireCharging, retry.isRequireBatteryNotLow, retry.networkType, retry.isPersisted))

        val service = Robolectric.buildService(LibraryPictureJobService::class.java).create().get()
        assertFalse(service.onStartJob(jobParameters(AppJob.LIBRARY_PICTURE_RETRY.id)))
        assertEquals(0L, scheduler.getPendingJob(AppJob.LIBRARY_PICTURES.id)!!.minLatencyMillis)

        LibraryJob.retryPictures(context, -1L)
        assertEquals(15.minutes.inWholeMilliseconds, scheduler.getPendingJob(AppJob.LIBRARY_PICTURE_RETRY.id)!!.minLatencyMillis)

        LibraryJob.retryPictures(context, null)
        assertEquals(null, scheduler.getPendingJob(AppJob.LIBRARY_PICTURE_RETRY.id))
    }

    @Test
    fun `a picture run counts previews resting when it began, and one that failed or could not read them is woken again within a day (ADR 0094)`() = runTest {
        val day = PREVIEW_RETRY_MS
        val hours = 5.hours.inWholeMilliseconds
        var clock = 100L
        val asked = ArrayList<Long>()
        val retries = ArrayList<Long?>()
        suspend fun run(index: suspend () -> Boolean, resting: (Long) -> Long?) = runCatching {
            indexPictures({ clock }, index, { asked += it; resting(it) }, { retries += it })
        }

        assertEquals(true, run({ clock += 1_000; true }) { null }.getOrNull())
        assertEquals(listOf(100L), asked)
        assertTrue(run({ false }) { hours }.isSuccess)
        assertTrue(run({ error("indexing failed") }) { null }.exceptionOrNull() is IllegalStateException)
        assertTrue(run({ error("indexing failed") }) { hours }.isFailure)
        assertEquals(false, run({ false }) { error("lookup failed") }.getOrNull())
        assertEquals(listOf(null, hours, day, hours, day), retries)

        assertTrue(run({ throw CancellationException("stopped") }) { null }.exceptionOrNull() is CancellationException)
        assertEquals(5, retries.size)
    }

    @Test
    fun `user downloads the system refuses to start as user-initiated still download in an ordinary job`() = runTest {
        val refusing = RefusingUserInitiated(scheduler)
        val settings = CacheSettings(downloadsOverMetered = true, downloadsOverRoaming = false)
        SeriesDownloadScheduler(refusing.context(context)) { settings }.schedule(automatic = false)

        assertEquals(listOf(true, false), refusing.attempts)
        val job = scheduler.getPendingJob(AppJob.USER_DOWNLOAD.id)!!
        assertFalse(job.isUserInitiated)
        assertTrue(job.isPersisted)
        assertEquals(JobInfo.NETWORK_TYPE_NOT_ROAMING, job.networkType)
    }

    @Test
    fun `automatic downloads wait for an unmetered network while user downloads follow the download settings (ADR 0027)`() = runTest {
        var settings = CacheSettings(downloadsOverMetered = false)
        val downloads = SeriesDownloadScheduler(context) { settings }
        fun network(job: AppJob) = scheduler.getPendingJob(job.id)!!.networkType

        downloads.schedule(automatic = true)
        downloads.schedule(automatic = false)
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED to JobInfo.NETWORK_TYPE_UNMETERED, network(AppJob.AUTOMATIC_DOWNLOAD) to network(AppJob.USER_DOWNLOAD))

        settings = CacheSettings(downloadsOverMetered = true, downloadsOverRoaming = true)
        downloads.schedule(automatic = true)
        downloads.schedule(automatic = false)
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED to JobInfo.NETWORK_TYPE_ANY, network(AppJob.AUTOMATIC_DOWNLOAD) to network(AppJob.USER_DOWNLOAD))
    }

    @Test
    fun `ensuring a lane schedules it only when it has no pending job`() = runTest {
        val counting = RefusingUserInitiated(scheduler, refuse = false)
        val downloads = SeriesDownloadScheduler(counting.context(context)) { CacheSettings() }
        downloads.schedule(automatic = true)

        downloads.ensureScheduled(automatic = true)
        assertEquals(listOf(AppJob.AUTOMATIC_DOWNLOAD.id), counting.scheduled)

        downloads.ensureScheduled(automatic = false)
        assertEquals(listOf(AppJob.AUTOMATIC_DOWNLOAD.id, AppJob.USER_DOWNLOAD.id), counting.scheduled)
        assertEquals(
            setOf(AppJob.AUTOMATIC_DOWNLOAD.id, AppJob.USER_DOWNLOAD.id),
            scheduler.allPendingJobs.map { it.id }.toSet(),
        )
    }

    private class RefusingUserInitiated(private val real: JobScheduler, private val refuse: Boolean = true) : JobScheduler() {
        val scheduled = mutableListOf<Int>()
        val attempts = mutableListOf<Boolean>()

        fun context(base: Context): Context = object : ContextWrapper(base) {
            override fun getSystemService(name: String): Any? =
                if (name == JOB_SCHEDULER_SERVICE) this@RefusingUserInitiated else super.getSystemService(name)
        }

        override fun schedule(job: JobInfo): Int {
            attempts += job.isUserInitiated
            if (refuse && job.isUserInitiated) throw IllegalArgumentException("Not in view")
            scheduled += job.id
            return real.schedule(job)
        }

        override fun enqueue(job: JobInfo, work: JobWorkItem) = real.enqueue(job, work)
        override fun cancel(jobId: Int) = real.cancel(jobId)
        override fun cancelAll() = real.cancelAll()
        override fun getAllPendingJobs(): List<JobInfo> = real.allPendingJobs
        override fun getPendingJob(jobId: Int): JobInfo? = real.getPendingJob(jobId)
    }
}

@Implements(JobScheduler::class)
class PlainJobScheduler
