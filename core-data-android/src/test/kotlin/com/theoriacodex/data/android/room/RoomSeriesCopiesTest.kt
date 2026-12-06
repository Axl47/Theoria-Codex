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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSeriesCopiesTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private var now = 100L
    private val repository = RoomSeriesRepository(database) { now }
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a")
    private val series = Series(id, "Series")

    @After fun close() = database.close()

    @Test
    fun `a manga's other-group copies count as one chapter, read once any copy is, while episodes count one by one (ADR 0253)`() = runTest {
        repository.store(series, copies)
        repository.setEntriesRead(id, listOf("/c/2a"), read = true)
        val anime = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/anime"), "anime")
        repository.store(anime, listOf(SeriesEntry("/e/1b", "Episode 1", 1f, "B"), SeriesEntry("/e/1a", "Episode 1", 1f, "A")))
        val behind = Series(SeriesId(id.source, "/series/b"), "Behind")
        repository.store(behind, listOf(SeriesEntry("/b/1", "Chapter 1")))
        listOf(id, anime.id, behind.id).forEach { repository.setFollowed(it, true) }

        val followed = repository.observeFollowed().first()

        assertEquals(listOf("anime", "Series", "Behind"), followed.map { it.series.title })
        assertEquals(listOf(2 to 2, 2 to 3, 1 to 1), followed.map { it.unreadCount to it.entryCount })
    }

    @Test
    fun `a new chapter from two groups is announced once in the preferred group, and a known chapter's new copy not at all (ADR 0250, 0253)`() = runTest {
        repository.store(series, copies.drop(2))
        repository.setFollowed(id, true)
        repository.setPreferredGroup(id, "B")
        now = 500L

        val announced = repository.storeEntries(id, listOf(SeriesEntry("/c/3b", "Chapter 3", 3f, "B"), SeriesEntry("/c/3a", "Chapter 3", 3f, "A")) + copies.drop(1))

        assertEquals(listOf("/c/3b"), announced.map { it.address })
        assertEquals(listOf(500L, 500L, 500L), repository.entries(id).filter { it.entry.address in setOf("/c/3b", "/c/3a", "/c/2b") }.map { it.firstSeenAtEpochMs })
        assertEquals(listOf(100L, 100L, 500L), repository.observeCheckInputs().first().single().arrivals.map { it.firstSeenAtEpochMs }.sorted())
    }

    @Test
    fun `a series read through one group's copy of its last chapter is not resumable (ADR 0248, 0253)`() = runTest {
        val other = Series(SeriesId(id.source, "/series/b"), "Other")
        repository.store(other, listOf(SeriesEntry("/d/2", "Two"), SeriesEntry("/d/1", "One")))
        repository.store(series, copies.drop(1))
        now = 200L
        repository.recordProgress(other.id, "/d/1", position = 9, length = 9)
        now = 300L
        repository.recordProgress(id, "/c/1", position = 9, length = 9)
        repository.recordProgress(id, "/c/2a", position = 9, length = 9)

        assertEquals("/d/2", repository.observeResumable().first()?.entry?.entry?.address)
    }

    @Test
    fun `switching a series' source keeps its shelves, and a preferred group is stored trimmed or cleared (ADR 0252, 0253)`() = runTest {
        val shelves = RoomSeriesShelves(database)
        repository.store(series, copies)
        val weekly = shelves.create("Weekly")!!
        shelves.setMember(weekly.id, id, member = true)
        repository.setPreferredGroup(id, "  Group B ")
        assertEquals("Group B", repository.series(id)!!.preferredGroup)

        val moved = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_2"), "/series/a"), "Series")
        assertTrue(repository.moveSeries(id, moved, copies))

        assertEquals(mapOf(moved.id to setOf(weekly.id)), shelves.observeMembers().first())
        assertEquals("Group B", repository.series(moved.id)!!.preferredGroup)
        repository.setPreferredGroup(moved.id, " ")
        assertNull(repository.series(moved.id)!!.preferredGroup)
    }

    private val copies = listOf(
        SeriesEntry("/c/4", "Chapter 4", 4f, "A"),
        SeriesEntry("/c/2b", "Chapter 2", 2f, "B"),
        SeriesEntry("/c/2a", "Chapter 2", 2f, "A"),
        SeriesEntry("/c/1", "Chapter 1", 1f, "A"),
    )
}
