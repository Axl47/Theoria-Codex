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
import com.theoriacodex.data.repository.readingChapters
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

    @Test
    fun `a copy the source stops listing changes neither its chapter's arrival nor the read count (ADR 0250, 0253)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2a", "Chapter 2", 2f, "A")))
        repository.setFollowed(id, true)
        now = 200L
        repository.storeEntries(id, listOf(SeriesEntry("/c/2b", "Chapter 2", 2f, "B"), SeriesEntry("/c/2a", "Chapter 2", 2f, "A")))
        repository.setEntriesRead(id, listOf("/c/2a", "/c/2b"), read = true)
        val before = repository.observeCheckInputs().first().single()

        repository.storeEntries(id, listOf(SeriesEntry("/c/2b", "Chapter 2", 2f, "B")))

        val after = repository.observeCheckInputs().first().single()
        assertEquals(1, after.readCount)
        assertEquals(before, after)
    }

    @Test
    fun `a first listing whose copies of a chapter straddle the follow announces it in no group, whichever is preferred (ADR 0250, 0253)`() = runTest {
        val day = 24 * 60 * 60 * 1_000L
        now = 10 * day
        listOf("A", "B").forEach { preferred ->
            val other = SeriesId(id.source, "/series/$preferred")
            repository.store(Series(other, "Other"))
            repository.setFollowed(other, true)
            repository.setPreferredGroup(other, preferred)
            val listing = listOf(
                SeriesEntry("/c/2b", "Chapter 2", 2f, "B", uploadedAtEpochMs = now),
                SeriesEntry("/c/2a", "Chapter 2", 2f, "A", uploadedAtEpochMs = now - 5 * day),
            )

            assertEquals(preferred, emptyList<SeriesEntry>(), repository.storeEntries(other, listing))
        }
    }

    @Test
    fun `groups padded with a tab are told apart the same way by the Following count and by Continue (ADR 0253)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2t", "Chapter 2", 2f, "A\t"), SeriesEntry("/c/2a", "Chapter 2", 2f, " A")))
        repository.setFollowed(id, true)
        repository.setEntriesRead(id, listOf("/c/2a"), read = true)

        val unread = repository.series(id)!!.let { stored -> repository.entries(id).readingChapters(stored).count { !it.done } }
        assertEquals(unread, repository.observeFollowed().first().single().unreadCount)
        assertEquals(0, unread)
    }

    @Test
    fun `an older unfinished series still resumes behind twenty newer ones finished through one group's copies (ADR 0248, 0253)`() = runTest {
        val older = Series(SeriesId(id.source, "/series/older"), "Older")
        repository.store(older, listOf(SeriesEntry("/o/2", "Two"), SeriesEntry("/o/1", "One")))
        now = 50L
        repository.recordProgress(older.id, "/o/1", position = 9, length = 9)
        repeat(SeriesDao.RESUMABLE_CANDIDATES) { index ->
            val finished = SeriesId(id.source, "/series/f$index")
            repository.store(Series(finished, "F$index"), copies.drop(2))
            now = 100L + index
            repository.recordProgress(finished, "/c/1", position = 9, length = 9)
            repository.recordProgress(finished, "/c/2a", position = 9, length = 9)
            repository.storeEntries(finished, copies.drop(1))
        }

        assertEquals("/o/2", repository.observeResumable().first()?.entry?.entry?.address)
    }

    private val copies = listOf(
        SeriesEntry("/c/4", "Chapter 4", 4f, "A"),
        SeriesEntry("/c/2b", "Chapter 2", 2f, "B"),
        SeriesEntry("/c/2a", "Chapter 2", 2f, "A"),
        SeriesEntry("/c/1", "Chapter 1", 1f, "A"),
    )
}
