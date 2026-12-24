package com.theoriacodex.app.series

import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.AppJob
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ChapterName
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.data.repository.SeriesUpdateInterval
import com.theoriacodex.data.repository.SeriesUpdate
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ExtensionRepos
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SeriesUpdateScheduleTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val series = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a"), "Series")
    private val followed = MutableStateFlow(false)
    private val settings = MutableStateFlow(AppSettings())

    private fun job(): JobInfo? = scheduler.getPendingJob(AppJob.SERIES_UPDATE.id)

    @Test
    fun `a saved-data read that fails leaves the check scheduled and the app running (ADR 0191)`() = runTest(UnconfinedTestDispatcher()) {
        val breaks = CompletableDeferred<Unit>()
        val failing = flow {
            emit(true)
            breaks.await()
            throw SQLiteException("disk I/O error")
        }
        val keeping = launch { keepSeriesUpdatesScheduled(context, failing, settings) }

        breaks.complete(Unit)
        runCurrent()

        assertTrue(keeping.isCompleted)
        assertEquals(12.hours.inWholeMilliseconds, job()!!.intervalMillis)
    }

    @Test
    fun `the check is scheduled only while a series is followed and the setting is on (ADR 0015)`() = runTest(UnconfinedTestDispatcher()) {
        val keeping = launch { keepSeriesUpdatesScheduled(context, followed, settings) }
        assertNull(job())

        followed.value = true
        val scheduled = job()!!
        assertEquals(12.hours.inWholeMilliseconds, scheduled.intervalMillis)
        assertTrue(scheduled.isPersisted)
        assertEquals(JobInfo.NETWORK_TYPE_ANY, scheduled.networkType)
        assertTrue(scheduled.isRequireBatteryNotLow)

        settings.value = AppSettings(seriesUpdateInterval = SeriesUpdateInterval.HOURS_6)
        assertEquals(6.hours.inWholeMilliseconds, job()!!.intervalMillis)

        settings.value = AppSettings(seriesUpdateInterval = SeriesUpdateInterval.OFF)
        assertNull(job())

        settings.value = AppSettings()
        followed.value = false
        assertNull(job())
        keeping.cancel()
    }

    @Test
    fun `a followed creator or a saved search alone keeps the check scheduled, and removing the last one cancels it (ADR 0250)`() = runTest(UnconfinedTestDispatcher()) {
        val searches = MutableStateFlow(emptyList<SavedSearchEntry>())
        val keeping = launch { keepSeriesUpdatesScheduled(context, anythingToCheck(followed, settings, searches, flowOf(false)), settings) }
        assertNull(job())

        searches.value = listOf(SavedSearchEntry("s", "Search", RecentSearchEntry(Query(QueryMode.Unified, listOf("tag"), emptyList(), SortMode.NEWEST, null), "s", 1), 1))
        assertTrue(job() != null)
        searches.value = emptyList()
        assertNull(job())

        settings.value = AppSettings(followedCreators = listOf(FollowedCreator(CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1"), "m1")))
        assertTrue(job() != null)
        settings.value = AppSettings()
        assertNull(job())
        keeping.cancel()
    }

    @Test
    fun `an installed extension with a repo alone keeps the check scheduled, also when the device's packages cannot be read (ADR 0292)`() = runTest(UnconfinedTestDispatcher()) {
        val tracked = MutableStateFlow(Result.success(false))
        val repos = object : ExtensionRepos by NoRepos {
            override suspend fun tracksUpdates() = tracked.value.getOrThrow()
        }
        val keeping = launch {
            keepSeriesUpdatesScheduled(context, anythingToCheck(followed, settings, flowOf(emptyList()), anyExtensionsToRefresh(repos, tracked)), settings)
        }
        assertNull(job())

        tracked.value = Result.success(true)
        assertTrue(job() != null)
        tracked.value = Result.failure(IllegalStateException("Package manager has died"))
        assertTrue(job() != null)
        settings.value = AppSettings(seriesUpdateInterval = SeriesUpdateInterval.OFF)
        assertNull(job())

        settings.value = AppSettings()
        tracked.value = Result.success(false)
        assertNull(job())
        keeping.cancel()
    }

    @Test
    fun `choosing Wi-Fi only schedules the check again to wait for an unmetered network, and back (ADR 0015)`() = runTest {
        val settings = MutableStateFlow(AppSettings())
        val keeping = launch { keepSeriesUpdatesScheduled(context, MutableStateFlow(true), settings) }
        runCurrent()
        assertEquals(JobInfo.NETWORK_TYPE_ANY, job()!!.networkType)

        settings.value = AppSettings(checkUpdatesOnWifiOnly = true)
        runCurrent()
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job()!!.networkType)

        settings.value = AppSettings()
        runCurrent()
        assertEquals(JobInfo.NETWORK_TYPE_ANY, job()!!.networkType)
        keeping.cancel()
    }

    @Test
    fun `a run on a metered network does nothing while Wi-Fi only is on (ADR 0015)`() {
        assertNull(AppSettings(checkUpdatesOnWifiOnly = true).backgroundCheckEvery { true })
        assertEquals(12.hours, AppSettings(checkUpdatesOnWifiOnly = true).backgroundCheckEvery { false })
        assertEquals(12.hours, AppSettings().backgroundCheckEvery { true })
    }

    @Test
    fun `a check scheduled before it waited for a healthy battery is scheduled again with that condition (ADR 0015)`() {
        scheduler.schedule(
            AppJob.SERIES_UPDATE.builder(context).setPeriodic(12.hours.inWholeMilliseconds)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build(),
        )

        scheduleSeriesUpdates(context, 12, wifiOnly = false)

        assertTrue(job()!!.isRequireBatteryNotLow)
        assertEquals(12.hours.inWholeMilliseconds, job()!!.intervalMillis)
    }

    @Test
    fun `a notification names the one new entry with its season, or counts several as chapters or episodes (ADR 0256)`() {
        val manga = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/manga/a"), "Manga")
        val anime = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/anime/a"), "Anime")
        val two = listOf(SeriesEntry("/e/6", "6"), SeriesEntry("/e/5", "5"))

        assertEquals("Chapter 5", newEntriesText(SeriesUpdate(manga, listOf(SeriesEntry("/c/5", "Chapter 5")))))
        assertEquals("2 new chapters", newEntriesText(SeriesUpdate(manga, two)))
        assertEquals("2 new episodes", newEntriesText(SeriesUpdate(anime, two)))
        assertEquals("Season 2 · Episode 1", newEntriesText(SeriesUpdate(anime, listOf(SeriesEntry("/s/2\n/e/1", "Episode 1", season = "Season 2")))))
    }

    @Test
    fun `one announced entry gets an action that opens it, by its kind's verb, unless several are new or one is replaced`() = runBlocking {
        val manager = context.getSystemService(NotificationManager::class.java)
        val anime = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/anime/a"), "Anime")
        fun posted(series: Series) = manager.activeNotifications.single { it.tag == series.id.toString() }.notification

        notifySeriesUpdate(context, SeriesUpdate(series, listOf(SeriesEntry("/c/5", "Chapter 5"))))
        val read = posted(series).actions.single()
        assertEquals("Read", read.title.toString())
        assertEquals(SeriesLink(series.id, "/c/5"), seriesLinkOfUri(checkNotNull(shadowOf(read.actionIntent).savedIntent.data)))
        assertEquals(SeriesLink(series.id), seriesLinkOfUri(checkNotNull(shadowOf(posted(series).contentIntent).savedIntent.data)))

        notifySeriesUpdate(context, SeriesUpdate(anime, listOf(SeriesEntry("/e/2", "Episode 2"))))
        assertEquals("Watch", posted(anime).actions.single().title.toString())

        notifySeriesUpdate(context, SeriesUpdate(series, listOf(SeriesEntry("/c/7", "7"), SeriesEntry("/c/6", "6"))))
        assertNull(posted(series).actions)

        notifySeriesUpdate(context, SeriesUpdate(series, listOf(SeriesEntry("/c/8", "8"))))
        assertNull(posted(series).actions)
    }

    @Test
    fun `series announced by separate checks are grouped under one summary`() = runBlocking {
        val manager = context.getSystemService(NotificationManager::class.java)
        val other = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/b"), "Other")
        fun summaries() = manager.activeNotifications.count { it.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 }

        notifySeriesUpdate(context, SeriesUpdate(series, listOf(SeriesEntry("/c/5", "Chapter 5"))))
        assertEquals(0, summaries())
        notifySeriesUpdate(context, SeriesUpdate(other, listOf(SeriesEntry("/c/2", "Chapter 2"))))
        assertEquals(1, summaries())
        assertEquals(3, manager.activeNotifications.size)
    }

    @Test
    fun `a failed download names its one chapter and opens its series, and across series counts them`() {
        val id = series.id
        val other = SeriesId(SourceKey.parseOrThrow("custom_mihon_2"), "/series/b")
        notifyDownloadsFailed(context, listOf(ChapterName(id, "Title", "Chapter 5")), noSpace = false, locked = false)

        val posted = context.getSystemService(NotificationManager::class.java).activeNotifications.single().notification
        assertEquals("Title", posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals("Chapter 5 could not be downloaded", posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(SeriesLink(id), seriesLinkOfUri(checkNotNull(shadowOf(posted.contentIntent).savedIntent.data)))
        val across = listOf(ChapterName(id, "Title", "Chapter 5"), ChapterName(other, "Other", "Chapter 2"))
        assertEquals(ChaptersNotice("2 downloads failed", null, null), failedNotice(across, locked = false))
        assertEquals(ChaptersNotice("Title", "2 downloads waiting · Extension unavailable", id), waitingNotice(2, Series(id, "Title"), locked = false))
    }

    @Test
    fun `a notification's address names its series`() {
        val id = series.id
        assertEquals(SeriesLink(id), seriesLinkOfUri(seriesUri(id)))
        assertEquals(SeriesLink(id, "/c/5?x=1&y"), seriesLinkOfUri(seriesUri(id, "/c/5?x=1&y")))
    }
}
