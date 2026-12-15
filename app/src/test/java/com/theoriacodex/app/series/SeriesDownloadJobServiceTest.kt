package com.theoriacodex.app.series

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobParameters
import android.app.job.JobService
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.AppJob
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.di.FeatureDependencies
import com.theoriacodex.app.di.SeriesDependencies
import com.theoriacodex.app.di.SourceDependencies
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.app.di.UpdateDependencies
import com.theoriacodex.app.di.WorkflowDependencies
import com.theoriacodex.app.customsites.CustomSitesController
import com.theoriacodex.data.repository.FakeSeriesTransport
import com.theoriacodex.data.repository.DownloadScheduler
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.storage.ApplicationDataState
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.SeriesId
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowJobService

@RunWith(RobolectricTestRunner::class)
@Config(application = DrainApplication::class, shadows = [FinishRecordingJobService::class])
class SeriesDownloadJobServiceTest {
    private val application = ApplicationProvider.getApplicationContext<DrainApplication>()
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a")
    private val repository = object : SeriesRepository by StoredOnly(StoredSeries(Series(id, "Series")), emptyList()) {
        override suspend fun storedEntry(id: SeriesId, address: String) = if (address == "/c/2") throw IOException("Disk error") else null
    }

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a run stopped by a storage failure says which chapter it found unavailable, reports the failure and retries later (ADR 0191, 0292)`() {
        val reports = mutableListOf<String>()
        val previous = Diagnostics.install { area, message, _ -> reports += "$area: $message" }
        val downloads = downloads()
        application.container = { seriesContainer(downloads) }
        runBlocking { downloads.download(id, listOf("/c/1", "/c/2")) }

        assertTrue(runUserLane())
        Diagnostics.install(previous ?: DiagnosticSink { _, _, _ -> })

        val posted = application.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertEquals(DOWNLOADS_FAILED_NOTIFICATION_ID, posted.id)
        assertEquals("1 download failed", posted.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(listOf("series: Chapter downloads paused"), reports)
    }

    private fun runUserLane(): Boolean {
        val service = Robolectric.buildService(SeriesDownloadJobService::class.java).create().get()
        val parameters = JobParameters::class.java.constructors.single { it.parameterCount == JOB_PARAMETER_COUNT }
            .newInstance(null, null, AppJob.USER_DOWNLOAD.id, null, null, null, 0, false, false, false, null, null, null) as JobParameters
        assertTrue(service.onStartJob(parameters))
        return Shadow.extract<FinishRecordingJobService>(service).finished.get(10, TimeUnit.SECONDS)
    }

    private fun downloads(): SeriesDownloads {
        return SeriesDownloads(
            store = OfflineMediaStore(folder.newFolder("downloads")),
            queueFile = folder.root.resolve("queue.json"),
            repository = repository,
            source = { null },
            covers = SeriesCovers { null },
            transport = FakeSeriesTransport(),
            scheduler = object : DownloadScheduler {
                override suspend fun schedule(automatic: Boolean) = Unit

                override suspend fun ensureScheduled(automatic: Boolean) = Unit
            },
            deleteAfterReading = { false },
        )
    }

    private fun seriesContainer(downloads: SeriesDownloads): TheoriaAppContainer {
        val scope = CoroutineScope(SupervisorJob())
        val series = SeriesDependencies(repository, { emptyList() }, { null }, NoExtensions, NoRepos, downloads, scope, SeriesCovers { null }, log = {})
        return object : TheoriaAppContainer {
            override val data: DataDependencies get() = error("unused")
            override val sources: SourceDependencies get() = error("unused")
            override val updates: UpdateDependencies get() = error("unused")
            override val features: FeatureDependencies get() = error("unused")
            override val workflows: WorkflowDependencies get() = error("unused")
            override val customSites: CustomSitesController get() = error("unused")
            override val series = series
            override val applicationScope = scope
        }
    }

    private companion object {
        const val JOB_PARAMETER_COUNT = 13
    }
}

@Implements(JobService::class)
class FinishRecordingJobService : ShadowJobService() {
    val finished = CompletableFuture<Boolean>()

    @Implementation
    override fun jobFinished(params: JobParameters, wantsReschedule: Boolean) {
        finished.complete(wantsReschedule)
    }
}

class DrainApplication : Application(), TheoriaAppContainerOwner {
    var container: suspend () -> TheoriaAppContainer = { error("No container") }

    override val appContainerState: StateFlow<ApplicationDataState<TheoriaAppContainer>> get() = error("unused")

    override fun startAppContainer() = Unit

    override suspend fun awaitAppContainer() = container()

    override suspend fun retryAppContainer() = awaitAppContainer()
}
