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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SeriesTurnoverTest {
    private var now = 100L
    private val database = database()
    private val repository = RoomSeriesRepository(database) { now }
    private val otherDatabase = database()
    private val other = RoomSeriesRepository(otherDatabase) { now }
    private val anime = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/anime"), "Show")
    private val id = anime.id
    private val flat = (3 downTo 1).map { SeriesEntry("/e$it", "Episode $it", it.toFloat()) }
    private val seasons = listOf(
        SeriesEntry("$S2/e3", "Episode 1", 1f, season = "Season 2"),
        SeriesEntry("$S1/e2", "Episode 2", 2f, season = "Season 1"),
        SeriesEntry("$S1/e1", "Episode 1", 1f, season = "Season 1"),
    )

    @After
    fun close() {
        database.close()
        otherDatabase.close()
    }

    @Test
    fun `progress saved under an episode's address from before a turnover goes to the episode listed now (ADR 0256)`() = runTest {
        repository.store(anime, flat)
        repository.recordProgress(id, "/e3", position = 10, length = 100)
        repository.store(anime, seasons)

        repository.recordProgress(id, "/e3", position = 60, length = 100)

        assertEquals(60L, repository.entries(id).single { it.entry.address == "$S2/e3" }.position)
        assertEquals("$S2/e3", repository.series(id)?.lastOpenedEntry)
        assertEquals("$S2/e3", repository.listedEntry(id, "/e3")?.entry?.address)
        assertEquals("$S2/e3", repository.storedEntry(id, "/e3")?.entry?.address)
        repository.store(anime, flat.drop(1))
        assertNull("a dropped episode that never moved stays unlisted", repository.listedEntry(id, "/e3"))
    }

    @Test
    fun `marks and their undo made with addresses from before a turnover act on the episodes listed now (ADR 0256)`() = runTest {
        repository.store(anime, flat)
        repository.recordProgress(id, "/e1", position = 10, length = 100)
        val undo = repository.setAllRead(id, read = true)
        repository.store(anime, seasons)

        repository.restoreProgress(id, undo)
        assertEquals(emptyList<String>(), repository.entries(id).filter { it.read }.map { it.entry.address })

        repository.setEntriesRead(id, listOf("/e2"), read = true)
        assertEquals(listOf("$S1/e2"), repository.entries(id).filter { it.read }.map { it.entry.address })

        val cleared = repository.setAllRead(id, read = false)
        repository.store(anime, flat)
        repository.restoreProgress(id, cleared)
        assertEquals("/e1", repository.series(id)?.lastOpenedEntry)
        assertEquals(listOf("/e2"), repository.entries(id).filter { it.read }.map { it.entry.address })
    }

    @Test
    fun `an episode counts once after a turnover, and not at all once it is unwatched (ADR 0256)`() = runTest {
        repository.store(anime, flat)
        repository.setFollowed(id, true)
        repository.recordProgress(id, "/e3", position = 100, length = 100)
        repository.store(anime, seasons)
        assertEquals(listOf("$S2/e3"), repository.seriesActivityInRange(0, 1_000).single().readEntriesInYear.map { it.entry.address })

        repository.setAllRead(id, read = false)

        assertFalse(repository.hasAnyProgress(id))
        assertFalse(repository.observeFollowed().first().single().started)
        assertEquals(emptyList<Long>(), repository.observeReadActivityTimestamps().first())
    }

    @Test
    fun `a switch to a source that lists the anime the old way carries the progress made since the turnover (ADR 0028, 0256)`() = runTest {
        repository.store(anime, flat)
        repository.recordProgress(id, "/e1", position = 100, length = 100)
        repository.recordProgress(id, "/e3", position = 10, length = 100)
        repository.store(anime, seasons)
        repository.setEntriesRead(id, listOf("$S1/e1"), read = false)
        repository.recordProgress(id, "$S1/e2", position = 100, length = 100)
        repository.recordProgress(id, "$S2/e3", position = 60, length = 100)
        val target = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_2"), "/target"), "Show")

        assertTrue(repository.moveSeries(id, target, (3 downTo 1).map { SeriesEntry("/t$it", "Ep $it", it.toFloat()) }))

        val carried = repository.entries(target.id).associateBy { it.entry.address }
        assertEquals(listOf("/t2"), carried.values.filter { it.read }.map { it.entry.address })
        assertEquals(60L, carried.getValue("/t3").position)
        assertEquals("/t3", repository.series(target.id)?.lastOpenedEntry)
    }

    @Test
    fun `a backup from before a turnover restores its progress onto the episodes the device lists now, and the reverse (ADR 0014, 0256)`() = runTest {
        for ((backedUp, listed) in listOf(flat to seasons, seasons to flat)) {
            val show = anime.copy(id = SeriesId(id.source, "/anime/${listed.first().address}"))
            repository.store(show, backedUp)
            repository.recordProgress(show.id, backedUp.last().address, position = 100, length = 100)
            repository.recordProgress(show.id, backedUp.first().address, position = 60, length = 100)
            other.store(show, listed)
            other.recordProgress(show.id, listed[1].address, position = 40, length = 100)

            repeat(2) { RoomProfileBackupStore(otherDatabase).merge(RoomProfileBackupStore(database).snapshot(includeRecents = false)) }

            val merged = other.entries(show.id)
            assertEquals(listed, merged.map { it.entry })
            assertEquals(listOf(60L, 40L, 100L), merged.map { it.position })
            assertEquals(listOf(false, false, true), merged.map { it.read })
            assertEquals(1, other.seriesActivityInRange(0, 1_000).single { it.series.series.id == show.id }.readEntriesInYear.size)
        }
    }

    @Test
    fun `a restored series Continues at the episode the device lists now (ADR 0014, 0256)`() = runTest {
        repository.store(anime, flat)
        repository.recordProgress(id, "/e3", position = 60, length = 100)
        other.store(anime, seasons)

        RoomProfileBackupStore(otherDatabase).merge(RoomProfileBackupStore(database).snapshot(includeRecents = false))

        assertEquals("$S2/e3", other.series(id)?.lastOpenedEntry)
    }

    private fun database() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()

    private companion object {
        const val S1 = "/s1\n"
        const val S2 = "/s2\n"
    }
}
