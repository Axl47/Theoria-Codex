package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSeriesRefreshWritesTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private var now = 100L
    private val repository = RoomSeriesRepository(database) { now }
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a")
    private val series = Series(id, "Series")
    private val listing = (4 downTo 1).map { SeriesEntry("/c/$it", "Chapter $it", number = it.toFloat(), uploadedAtEpochMs = it * 10L) }

    @After fun close() = database.close()

    private fun rowIds(): Map<String, Long> = database.openHelper.readableDatabase.query("SELECT rowid, address FROM series_entries").use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.getString(1), cursor.getLong(0)) }
    }

    private fun writtenSince(before: Map<String, Long>): Set<String> = rowIds().filter { (address, row) -> before[address] != row }.keys

    @Test
    fun `a refresh that lists exactly what is stored rewrites no chapter row (ADR 0287)`() = runTest {
        repository.store(series, listing)
        repository.recordProgress(id, "/c/1", position = 3, length = 3)
        val before = rowIds()
        now = 500L

        assertTrue(repository.storeEntries(id, listing).isEmpty())

        assertEquals(emptySet<String>(), writtenSince(before))
        assertEquals(500L, repository.series(id)?.checkedAtEpochMs)
        assertTrue(repository.storedEntry(id, "/c/1")!!.read)
    }

    @Test
    fun `a refresh rewrites only the chapters that were added, changed or newly withdrawn (ADR 0287)`() = runTest {
        repository.store(series, listing)
        val before = rowIds()
        val refreshed = listOf(listing[0], listing[1].copy(name = "Chapter 3: Renamed"), listing[2], SeriesEntry("/c/0", "Prologue", number = 0f))

        repository.storeEntries(id, refreshed)

        assertEquals(setOf("/c/3", "/c/0", "/c/1"), writtenSince(before))
        assertEquals("Chapter 3: Renamed", repository.storedEntry(id, "/c/3")?.entry?.name)
        assertEquals(NOT_LISTED, repository.storedEntry(id, "/c/1")?.sourceOrder)
    }

    @Test
    fun `a relisting of a series whose chapters all arrived after the follow is stamped at the follow (ADR 0250)`() = runTest {
        repository.store(series)
        repository.setFollowed(id, true)
        now = 500L
        val first = listOf(SeriesEntry("/c/2", "Chapter 2", uploadedAtEpochMs = 400L), SeriesEntry("/c/1", "Chapter 1", uploadedAtEpochMs = 300L))
        assertEquals(first, repository.storeEntries(id, first))
        now = 900L

        val announced = repository.storeEntries(id, listOf(SeriesEntry("/v2/2", "Chapter 2"), SeriesEntry("/v2/1", "Chapter 1")))

        assertTrue(announced.isEmpty())
        assertEquals(listOf(100L, 100L), repository.entries(id).filter { it.entry.address.startsWith("/v2") }.map { it.firstSeenAtEpochMs })
    }
}
