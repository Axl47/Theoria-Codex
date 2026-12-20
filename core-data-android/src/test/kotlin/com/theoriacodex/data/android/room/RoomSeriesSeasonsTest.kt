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
class RoomSeriesSeasonsTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private val repository = RoomSeriesRepository(database)
    private val id = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/anime/a")
    private val series = Series(id, "Anime")

    @After fun close() = database.close()

    @Test
    fun `an entry's season is stored, read back and updated when the listing refreshes (ADR 0256)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/s1\n/e1", "Episode 1", 1f, season = "Season 1")))
        assertEquals(listOf("Season 1"), repository.entries(id).map { it.entry.season })

        repository.store(series, listOf(SeriesEntry("/s1\n/e1", "Episode 1", 1f, season = "Part 1")))
        assertEquals(listOf("Part 1"), repository.entries(id).map { it.entry.season })

        repository.store(series, listOf(SeriesEntry("/s1\n/e1", "Episode 1", 1f)))
        assertEquals(listOf(null), repository.entries(id).map { it.entry.season })
    }

    @Test
    fun `episodes of two seasons sharing a number never pair as one moved entry (ADR 0256)`() = runTest {
        val one = SeriesEntry("/s1\n/e1", "Episode 1", 1f, season = "Season 1")
        val two = SeriesEntry("/s2\n/e1", "Episode 1", 1f, season = "Season 2")
        val other = SeriesEntry("/s1\n/e2", "Episode 2", 2f, season = "Season 1")
        repository.store(series, listOf(one, other))
        repository.recordProgress(id, one.address, position = 3, length = 5)

        assertEquals(listOf(two), repository.store(series, listOf(two, other)))
        assertEquals(0L, repository.entries(id).single { it.entry.address == two.address }.position)
    }

    @Test
    fun `an anime that turns season-based keeps each episode's progress by its own address, and announces nothing (ADR 0015, 0256)`() = runTest {
        val flat = listOf(SeriesEntry("/e3", "Episode 3", 3f), SeriesEntry("/e2", "Episode 2", 2f), SeriesEntry("/e1", "Episode 1", 1f))
        repository.store(series, flat)
        repository.setEntriesRead(id, listOf("/e1"), read = true)
        repository.recordProgress(id, "/e3", position = 3, length = 5)
        val seasons = listOf(
            SeriesEntry("/s2\n/e4", "Episode 2", 2f, season = "Season 2"),
            SeriesEntry("/s2\n/e3", "Episode 1", 1f, season = "Season 2"),
            SeriesEntry("/s1\n/e2", "Episode 2", 2f, season = "Season 1"),
            SeriesEntry("/s1\n/e1", "Episode 1", 1f, season = "Season 1"),
        )

        assertEquals(emptyList<SeriesEntry>(), repository.store(series, seasons))
        val listed = repository.entries(id).associateBy { it.entry.address }
        assertEquals(3L, listed.getValue("/s2\n/e3").position)
        assertTrue(listed.getValue("/s1\n/e1").read)
        assertEquals(0L, listed.getValue("/s2\n/e4").position)
        assertEquals("/s2\n/e3", repository.series(id)?.lastOpenedEntry)

        repository.recordProgress(id, "/s2\n/e3", position = 4, length = 5)
        repository.setEntriesRead(id, listOf("/s1\n/e2"), read = true)
        assertEquals(emptyList<SeriesEntry>(), repository.store(series, flat))
        val back = repository.entries(id).associateBy { it.entry.address }
        assertEquals(4L, back.getValue("/e3").position)
        assertTrue(back.getValue("/e2").read)
        assertEquals("/e3", repository.series(id)?.lastOpenedEntry)
    }

    @Test
    fun `a season missing from the regrouping listing moves nothing by number, and keeps its progress when it lists (ADR 0015, 0256)`() = runTest {
        repository.store(series, (4 downTo 1).map { SeriesEntry("/e$it", "Episode $it", it.toFloat()) })
        repository.recordProgress(id, "/e1", position = 1, length = 5)
        repository.recordProgress(id, "/e3", position = 3, length = 5)
        val secondOnly = listOf(SeriesEntry("/s2\n/x2", "Episode 2", 2f, season = "Season 2"), SeriesEntry("/s2\n/x1", "Episode 1", 1f, season = "Season 2"))

        repository.store(series, secondOnly)
        assertEquals(listOf(0L, 0L), repository.entries(id).filter { it.sourceOrder >= 0 }.map { it.position })

        val firstAgain = listOf(SeriesEntry("/s1\n/e2", "Episode 2", 2f, season = "Season 1"), SeriesEntry("/s1\n/e1", "Episode 1", 1f, season = "Season 1"))
        assertEquals(emptyList<SeriesEntry>(), repository.store(series, secondOnly + firstAgain))
        assertEquals(1L, repository.entries(id).single { it.entry.address == "/s1\n/e1" }.position)
    }

    @Test
    fun `seasonal episodes that gain their season labels are not a regrouping, so a new one is announced (ADR 0015, 0256)`() = runTest {
        val unlabelled = SeriesEntry("/s1\n/e1", "Episode 1", 1f)
        repository.store(series, listOf(unlabelled))
        val arrived = SeriesEntry("/s1\n/e2", "Episode 2", 2f, season = "Season 1")

        assertEquals(listOf(arrived), repository.store(series, listOf(arrived, unlabelled.copy(season = "Season 1"))))
    }

    @Test
    fun `a regrouped episode at a new address keeps its progress only by a number no other episode shares (ADR 0015, 0256)`() = runTest {
        val flat = listOf(SeriesEntry("/e2", "Episode 2", 2f), SeriesEntry("/e1", "Episode 1", 1f))
        repository.store(series, listOf(SeriesEntry("/e9", "Episode 9", 9f)) + flat)
        repository.store(series, flat)
        repository.recordProgress(id, "/e1", position = 1, length = 5)
        repository.recordProgress(id, "/e2", position = 2, length = 5)
        val continued = listOf(SeriesEntry("/s2\n/x2", "Episode 2", 2f, season = "Season 2"), SeriesEntry("/s1\n/x1", "Episode 1", 1f, season = "Season 1"))

        repository.store(series, continued)
        assertEquals(listOf(2L, 1L), repository.entries(id).filter { it.sourceOrder >= 0 }.map { it.position })
        val ninth = SeriesEntry("/s2\n/x9", "Episode 9", 9f, season = "Season 2")
        assertEquals(listOf(ninth), repository.store(series, listOf(ninth) + continued))

        val other = series.copy(id = SeriesId(id.source, "/anime/b"))
        repository.store(other, listOf(SeriesEntry("/e2", "Episode 2", 2f), SeriesEntry("/e1", "Episode 1", 1f)))
        repository.recordProgress(other.id, "/e1", position = 1, length = 5)
        val restarted = listOf(SeriesEntry("/s2\n/x2", "Episode 1", 1f, season = "Season 2"), SeriesEntry("/s1\n/x1", "Episode 1", 1f, season = "Season 1"))
        repository.store(other, restarted)
        assertEquals(listOf(0L, 0L), repository.entries(other.id).filter { it.sourceOrder >= 0 }.map { it.position })
    }
}
