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
}
