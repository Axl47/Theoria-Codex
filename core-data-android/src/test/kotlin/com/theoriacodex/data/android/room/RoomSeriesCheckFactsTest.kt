package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.EntryFacts
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.SeriesCheckFacts
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.checkFollowed
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSeriesCheckFactsTest {
    private var now = 100L
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private val repository = RoomSeriesRepository(database) { now }
    private val source = FakeSource("custom_mihon_1")

    @After fun close() = database.close()

    private fun series(address: String) = Series(SeriesId(source.key, address), address.drop(1))

    private suspend fun follow(series: Series, entries: List<SeriesEntry>? = null) {
        repository.store(series, entries)
        repository.setFollowed(series.id, true)
    }

    private fun attempted(series: Series, at: Long) =
        database.openHelper.writableDatabase.execSQL("UPDATE series SET attempted_at_epoch_ms = $at WHERE address = '${series.id.address}'")

    @Test
    fun `one query gives every followed series its check time, attempt time and chapter facts, and nothing of an unfollowed one (ADR 0287)`() = runTest {
        val busy = series("/busy")
        val read = SeriesEntry("/busy/1", "1", number = 1f, translatorGroup = "X", uploadedAtEpochMs = 40)
        val unread = SeriesEntry("/busy/2", "2", number = 2f, uploadedAtEpochMs = 50)
        follow(busy, listOf(unread, read))
        repository.setEntriesRead(busy.id, listOf(read.address), read = true)
        now = 200
        repository.storeEntries(busy.id, listOf(unread))
        attempted(busy, at = 150)
        follow(series("/empty"))
        repository.store(series("/unfollowed"), listOf(SeriesEntry("/unfollowed/1", "1")))

        assertEquals(
            listOf(
                SeriesCheckFacts(
                    busy.id, "busy", checkedAtEpochMs = 200, attemptedAtEpochMs = 150,
                    listOf(EntryFacts(1f, "X", 40, 100, read = true, listed = false), EntryFacts(2f, null, 50, 100, read = false, listed = true)),
                ),
                SeriesCheckFacts(series("/empty").id, "empty", checkedAtEpochMs = null, attemptedAtEpochMs = null, emptyList()),
            ),
            repository.checkFacts().sortedBy { it.title }.map { facts -> facts.copy(entries = facts.entries.sortedBy { it.number }) },
        )
    }

    @Test
    fun `a background run decides what is due without reading any series or chapter list one at a time (ADR 0287)`() = runTest {
        val quietUploads = List(5) { SeriesEntry("/c/$it", "$it", uploadedAtEpochMs = now - (300 + 7 * it).days.inWholeMilliseconds) }
        repeat(4) { follow(series("/quiet$it"), quietUploads.map { entry -> entry.copy(address = "/quiet$it${entry.address}") }) }
        val due = series("/due")
        follow(due)
        source.chapters[due.id] = listOf(SeriesEntry("/due/1", "1"))
        now += 1.hours.inWholeMilliseconds
        val counting = CountingReads(repository)

        val run = counting.checkFollowed(sourcesOn(source), 6.hours, now)

        assertEquals(listOf(1, 4), listOf(run.checked, run.notDue))
        assertEquals(listOf("series /due", "entries /due"), counting.reads)
    }

    @Test
    fun `a run asks first about the series it checked longest ago, and before those about one never checked (ADR 0287)`() = runTest {
        val recent = series("/recent")
        val old = series("/old")
        val never = series("/never")
        now = 200
        follow(recent, listOf(SeriesEntry("/recent/1", "1")))
        now = 100
        follow(old, listOf(SeriesEntry("/old/1", "1")))
        follow(never)
        now = 300

        repository.checkFollowed(sourcesOn(source), now = now)

        assertEquals(listOf(never.id, old.id, recent.id), source.asked)
    }

    @Test
    fun `an unrelated write to a series keeps its attempt time (ADR 0287)`() = runTest {
        val kept = series("/kept")
        follow(kept, listOf(SeriesEntry("/kept/1", "1")))
        attempted(kept, at = 150)

        repository.setPreferredGroup(kept.id, "X")
        repository.storeEntries(kept.id, listOf(SeriesEntry("/kept/2", "2"), SeriesEntry("/kept/1", "1")))
        repository.store(kept.copy(title = "Renamed"))

        assertEquals(150L, repository.series(kept.id)?.attemptedAtEpochMs)
        assertEquals(listOf(150L), repository.checkFacts().map { it.attemptedAtEpochMs })
    }

    @Test
    fun `followed-series reads search the followed index (ADR 0287)`() {
        for (sql in listOf(SeriesDao.CHECK_INPUTS, "SELECT source, address FROM series WHERE followed = 1")) {
            val plan = database.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("detail"))) }
            }
            assertTrue("$sql: $plan", plan.any { "index_series_followed" in it })
        }
    }

    private class CountingReads(private val inner: SeriesRepository) : SeriesRepository by inner {
        val reads = mutableListOf<String>()

        override fun observeFollowed(): Flow<List<FollowedSeries>> = inner.observeFollowed().also { reads += "followed" }

        override suspend fun series(id: SeriesId): StoredSeries? = inner.series(id).also { reads += "series ${id.address}" }

        override suspend fun entries(id: SeriesId): List<StoredSeriesEntry> = inner.entries(id).also { reads += "entries ${id.address}" }
    }
}
