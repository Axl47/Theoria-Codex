package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.checks.SeriesArrival
import com.theoriacodex.data.repository.StoredSeriesEntry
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
    fun `a series read through one group's copy of its last chapter is not resumable (ADR 0248, 0253)`() = runTest {
        val other = Series(SeriesId(id.source, "/series/b"), "Other")
        repository.store(other, listOf(SeriesEntry("/d/2", "Two"), SeriesEntry("/d/1", "One")))
        repository.store(series, copies.drop(1))
        now = 200L
        repository.recordProgress(other.id, "/d/1", position = 9, length = 9)
        now = 300L
        repository.recordProgress(id, "/c/1", position = 9, length = 9)
        repository.recordProgress(id, "/c/2a", position = 9, length = 9)

        assertEquals("/d/2", repository.observeResumableSeries().first().firstOrNull()?.entry?.entry?.address)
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
    fun `groups padded with a tab are told apart the same way by the Following count and by Continue (ADR 0253)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2t", "Chapter 2", 2f, "A\t"), SeriesEntry("/c/2a", "Chapter 2", 2f, " A")))
        repository.setFollowed(id, true)
        repository.setEntriesRead(id, listOf("/c/2a"), read = true)

        val unread = repository.series(id)!!.let { stored -> repository.entries(id).readingChapters(stored).count { !it.done } }
        assertEquals(unread, repository.observeFollowed().first().single().unreadCount)
        assertEquals(0, unread)
    }

    @Test
    fun `an older unfinished series still resumes behind newer ones finished through one group's copies (ADR 0248, 0253)`() = runTest {
        val older = Series(SeriesId(id.source, "/series/older"), "Older")
        repository.store(older, listOf(SeriesEntry("/o/2", "Two"), SeriesEntry("/o/1", "One")))
        now = 50L
        repository.recordProgress(older.id, "/o/1", position = 9, length = 9)
        repeat(20) { index ->
            val finished = SeriesId(id.source, "/series/f$index")
            repository.store(Series(finished, "F$index"), copies.drop(2))
            now = 100L + index
            repository.recordProgress(finished, "/c/1", position = 9, length = 9)
            repository.recordProgress(finished, "/c/2a", position = 9, length = 9)
            repository.storeEntries(finished, copies.drop(1))
        }

        assertEquals("/o/2", repository.observeResumableSeries().first().firstOrNull()?.entry?.entry?.address)
    }

    @Test
    fun `the check inputs count a chapter once across its copies, read once any copy is, also for copies stored before arrivals were shared (ADR 0291)`() = runTest {
        repository.store(series)
        repository.setFollowed(id, true)
        database.seriesDao().upsertEntries(copies.mapIndexed { order, entry -> StoredSeriesEntry(entry, order, firstSeenAtEpochMs = 100L + order).toEntity(id) })

        val unread = repository.observeCheckInputs().first().single()
        repository.setEntriesRead(id, listOf("/c/2a"), read = true)
        val read = repository.observeCheckInputs().first().single()

        assertEquals(listOf(SeriesArrival(100L, false), SeriesArrival(101L, false), SeriesArrival(103L, false)), unread.arrivals.sortedBy { it.firstSeenAtEpochMs })
        assertEquals(listOf(SeriesArrival(100L, false), SeriesArrival(101L, true), SeriesArrival(103L, false)), read.arrivals.sortedBy { it.firstSeenAtEpochMs })
        assertEquals(1, read.readCount)
    }

    @Test
    fun `a chapter read through a copy the source then drops stays read while another group's copy is listed (ADR 0291)`() = runTest {
        repository.store(series, copies)
        repository.setFollowed(id, true)
        repository.setEntriesRead(id, listOf("/c/2a"), read = true)
        val before = repository.observeCheckInputs().first().single()
        now = 200L

        repository.store(series, copies - copies[2])

        val after = repository.observeCheckInputs().first().single()
        assertEquals(2, after.arrivals.count { !it.read })
        assertEquals(before.readCount, after.readCount)
    }

    @Test
    fun `dropping a read chapter that shares a release with a retained unread chapter keeps the read count unchanged (ADR 0291)`() = runTest {
        val vol1 = SeriesEntry("/v1/1", "Vol 1 Chapter 1", 1f, "A")
        val vol2 = SeriesEntry("/v2/1", "Vol 2 Chapter 1", 1f, "A")
        repository.store(series, listOf(vol2, vol1))
        repository.setFollowed(id, true)
        repository.setEntriesRead(id, listOf(vol1.address), read = true)
        val before = repository.observeCheckInputs().first().single()

        repository.store(series, listOf(vol2))

        val after = repository.observeCheckInputs().first().single()
        assertEquals(1, before.readCount)
        assertEquals(before.readCount, after.readCount)
    }

    private val copies = listOf(
        SeriesEntry("/c/4", "Chapter 4", 4f, "A"),
        SeriesEntry("/c/2b", "Chapter 2", 2f, "B"),
        SeriesEntry("/c/2a", "Chapter 2", 2f, "A"),
        SeriesEntry("/c/1", "Chapter 1", 1f, "A"),
    )
}
