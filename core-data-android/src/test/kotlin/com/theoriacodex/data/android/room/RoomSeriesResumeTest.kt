package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSeriesResumeTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private var now = 100L
    private val repository = RoomSeriesRepository(database) { now }
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a")
    private val series = Series(id, "Series")

    @After fun close() = database.close()

    @Test
    fun `resumable is the newest read series with an unread entry, followed or not (ADR 0248)`() = runTest {
        val other = Series(SeriesId(id.source, "/series/b"), "Other")
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.store(other, listOf(SeriesEntry("/d/1", "One")))
        assertTrue(repository.observeResumableSeries().first().isEmpty())

        now = 200L
        repository.recordProgress(id, "/c/1", position = 3, length = 9)
        assertEquals("/c/1", repository.observeResumableSeries().first().firstOrNull()?.entry?.entry?.address)

        now = 300L
        repository.setEntriesRead(id, listOf("/c/1"), read = true)
        repository.recordProgress(id, "/c/1", position = 9, length = 9)
        val next = repository.observeResumableSeries().first().firstOrNull()
        assertEquals("/c/2", next?.entry?.entry?.address)
        assertFalse(repository.series(id)!!.followed)

        repository.setEntriesRead(id, listOf("/c/2"), read = true)
        assertTrue(repository.observeResumableSeries().first().isEmpty())
    }

    @Test
    fun `a delisted read chapter neither crashes nor ranks the resumable series (ADR 0248)`() = runTest {
        val other = Series(SeriesId(id.source, "/series/b"), "Other")
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.store(other, listOf(SeriesEntry("/d/2", "Two"), SeriesEntry("/d/1", "One")))
        now = 200L
        repository.recordProgress(other.id, "/d/1", position = 3, length = 9)
        now = 300L
        repository.recordProgress(id, "/c/1", position = 3, length = 9)
        assertEquals(listOf("/series/a", "/series/b"), repository.observeResumableSeries().first().map { it.series.id.address })

        repository.storeEntries(id, listOf(SeriesEntry("/c/2", "Chapter 2")))
        val resumable = repository.observeResumableSeries().first().firstOrNull()
        assertEquals("/series/b", resumable?.series?.id?.address)
        assertEquals(200L, resumable?.lastReadAtEpochMs)
    }

    @Test
    fun `resuming follows the newest opened chapter and reports the last read time (ADR 0248)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/3", "Chapter 3"), SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        now = 200L
        repository.recordProgress(id, "/c/1", position = 3, length = 9)
        assertEquals("/c/1", repository.observeResumableSeries().first().firstOrNull()?.entry?.entry?.address)
        now = 300L
        repository.setEntriesRead(id, listOf("/c/1"), read = true)
        repository.recordProgress(id, "/c/2", position = 2, length = 9)
        assertEquals("/c/2", repository.observeResumableSeries().first().firstOrNull()?.entry?.entry?.address)
        assertEquals(300L, repository.observeResumableSeries().first().firstOrNull()?.lastReadAtEpochMs)
    }
}
