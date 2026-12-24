package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.DownloadScheduler
import com.theoriacodex.data.repository.FakeSeriesTransport
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.checkFollowed
import com.theoriacodex.data.repository.ChapterDownload
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CancelledAutomaticDownloadTest {
    @get:Rule val folder = TemporaryFolder()

    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private val repository = RoomSeriesRepository(database)
    private val source = FakeSource("custom_mihon_1")
    private val series = Series(SeriesId(source.key, "/series/a"), "Series")
    private val chapters = (1..3).map { SeriesEntry("/c/$it", "Chapter $it") }

    @After fun close() = database.close()

    @Test fun `an automatic download the user cancels stays out at the next check, which still queues a later chapter (ADR 0027)`() = runTest {
        val downloads = SeriesDownloads(
            store = OfflineMediaStore(folder.newFolder("downloads")),
            queueFile = folder.root.resolve("queue.json"),
            repository = repository,
            source = { source },
            covers = SeriesCovers { null },
            transport = FakeSeriesTransport(),
            scheduler = object : DownloadScheduler {
                override suspend fun schedule(automatic: Boolean) = Unit

                override suspend fun ensureScheduled(automatic: Boolean) = Unit
            },
            deleteAfterReading = { false },
        )
        suspend fun checked(listed: Int): Set<String> {
            source.chapters[series.id] = chapters.take(listed).asReversed()
            repository.checkFollowed(sourcesOn(source)) { downloads.downloadNew(it) }
            return downloads.states(series.id).first().filterValues { it is ChapterDownload.Queued }.keys
        }
        repository.store(series)
        repository.setFollowed(series.id, true)
        repository.setDownloadNewChapters(series.id, true)
        checked(listed = 1)
        assertEquals(setOf("/c/2"), checked(listed = 2))

        downloads.delete(series.id, "/c/2")

        assertEquals(emptySet<String>(), checked(listed = 2))
        assertEquals(setOf("/c/3"), checked(listed = 3))
    }
}
