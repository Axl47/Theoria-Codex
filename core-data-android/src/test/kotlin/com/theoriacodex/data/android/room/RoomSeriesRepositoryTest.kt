package com.theoriacodex.data.android.room

import android.content.Context
import java.util.concurrent.ConcurrentLinkedQueue
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.EntryProgressRestore
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomSeriesRepositoryTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private var now = 100L
    private val repository = RoomSeriesRepository(database) { now }
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a")
    private val series = Series(
        id, "Series", coverUrl = "https://cdn.test/c.jpg", author = "Author", genres = listOf("Action", "Long Strip"), language = "en",
        memo = """{"slug":"a"}""",
    )

    @After fun close() = database.close()

    @Test
    fun `a stored series reads back as it was stored, unfollowed and unread`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2", 2f, "Group", 2_000L, """{"id":2}"""), SeriesEntry("/c/1", "Chapter 1")))

        val stored = repository.series(id)!!
        assertEquals(series, stored.series)
        assertFalse(stored.followed)
        assertNull(stored.readingMode)
        val entries = repository.entries(id)
        assertEquals(listOf("/c/2", "/c/1"), entries.map { it.entry.address })
        assertEquals(SeriesEntry("/c/2", "Chapter 2", 2f, "Group", 2_000L, """{"id":2}"""), entries.first().entry)
        assertTrue(entries.none { it.read })
        assertTrue(repository.observeFollowed().first().isEmpty())
    }

    @Test
    fun `a shared stub is stored only when the series is absent (ADR 0240)`() = runTest {
        repository.store(series)
        assertFalse(repository.storeIfAbsent(Series(id, "Renamed")))
        assertEquals(series, repository.series(id)?.series)

        val other = Series(SeriesId(id.source, "/series/b"), "Shared")
        assertTrue(repository.storeIfAbsent(other))
        assertEquals(other, repository.series(other.id)?.series)
        assertFalse(repository.series(other.id)!!.followed)
    }

    @Test
    fun `any progress counts, including a last opened entry at its start and a delisted one (ADR 0240)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        assertFalse(repository.hasAnyProgress(id))

        repository.setEntriesRead(id, listOf("/c/1"), read = true)
        repository.storeEntries(id, listOf(SeriesEntry("/c/2", "Chapter 2")))
        assertNull(repository.series(id)?.lastOpenedEntry)
        assertTrue("Delisted progress", repository.hasAnyProgress(id))

        val opened = Series(SeriesId(id.source, "/series/b"), "Opened")
        repository.store(opened, listOf(SeriesEntry("/e/1", "Episode 1")))
        repository.recordProgress(opened.id, "/e/1", position = 0, length = null)
        assertTrue("Opened at 0 ms", repository.hasAnyProgress(opened.id))
    }

    @Test
    fun `whether any series is followed, and one entry while its source lists it (ADR 0015)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        assertFalse(repository.observeHasFollowed().first())
        repository.setFollowed(id, true)
        assertTrue(repository.observeHasFollowed().first())
        repository.setFollowed(id, false)
        assertFalse(repository.observeHasFollowed().first())

        assertEquals("Chapter 1", repository.listedEntry(id, "/c/1")?.entry?.name)
        assertNull(repository.listedEntry(id, "/c/9"))
        repository.storeEntries(id, listOf(SeriesEntry("/c/2", "Chapter 2")))
        assertNull("Dropped by its source", repository.listedEntry(id, "/c/1"))
        assertEquals(listOf("/c/2"), repository.observeEntries(id).first().map { it.entry.address })
        assertEquals("Still stored", "Chapter 1", repository.storedEntry(id, "/c/1")?.entry?.name)
    }

    @Test
    fun `a chapter keeps how far into its page the reader was until another page is reached (ADR 0192)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1")))
        suspend fun offset() = repository.entries(id).single().pageOffset

        repository.recordProgress(id, "/c/1", position = 3, length = 9, pageOffset = 0.4f)
        assertEquals(0.4f, offset())
        repository.recordProgress(id, "/c/1", position = 3, length = 9)
        assertEquals(0.4f, offset())
        repository.recordProgress(id, "/c/1", position = 4, length = 9)
        assertNull(offset())
        repository.recordProgress(id, "/c/1", position = 4, length = 9, pageOffset = 7f)
        assertEquals(1f, offset())
        repository.setEntriesRead(id, listOf("/c/1"), read = false)
        assertNull(offset())
        repository.recordProgress(id, "/c/1", position = 2, length = 9, pageOffset = 0.3f)
        repository.setAllRead(id, read = false)
        assertNull(offset())
        repository.recordProgress(id, "/c/1", position = 2, length = 9, pageOffset = 0.3f)
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 2L, 9L, null, null, null)
        assertEquals(0.3f, offset())
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 5L, 9L, null, null, null)
        assertNull(offset())
    }

    @Test
    fun `a restored chapter brings its place inside the page when it is as far or further (ADR 0192)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1")))
        suspend fun offset() = repository.entries(id).single().pageOffset

        repository.recordProgress(id, "/c/1", position = 2, length = 9)
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 2L, 9L, null, null, 0.3f)
        assertEquals(0.3f, offset())
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 2L, 9L, null, null, 0.2f)
        assertEquals("The farther offset on the same page wins", 0.3f, offset())
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 2L, 9L, null, null, null)
        assertEquals("A backup without an offset keeps the device's", 0.3f, offset())
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 2L, 9L, null, null, 0.8f)
        assertEquals("The farther offset on the same page wins", 0.8f, offset())
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 1L, 9L, null, null, 0.9f)
        assertEquals("An earlier page leaves it alone", 0.8f, offset())
        database.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/c/1", false, 6L, 9L, null, null, 0.5f)
        assertEquals(6L, repository.entries(id).single().position)
        assertEquals(0.5f, offset())
    }

    @Test
    fun `progress marks the entry opened last, and an entry read at its last page`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))

        repository.recordProgress(id, "/c/1", position = 1, length = null)
        assertEquals("/c/1", repository.series(id)!!.lastOpenedEntry)
        assertEquals(0, repository.entries(id).last().position)

        repository.recordProgress(id, "/c/1", position = 3, length = 4)
        assertEquals(3, repository.entries(id).last().position)
        assertFalse(repository.entries(id).last().read)

        repository.recordProgress(id, "/c/1", position = 4, length = 4)
        assertTrue(repository.entries(id).last().read)
        assertFalse(repository.entries(id).first().read)
    }

    @Test
    fun `an anime series' episode is watched from 85 percent of its duration, its source telling the kind`() = runTest {
        val anime = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_1"), "/anime/a"), "Anime")
        repository.store(anime, listOf(SeriesEntry("/e/1", "Episode 1")))

        repository.recordProgress(anime.id, "/e/1", position = 1_000_000, length = 1_440_000)
        assertEquals(1_000_000L to false, repository.entries(anime.id).single().let { it.position to it.read })

        repository.recordProgress(anime.id, "/e/1", position = 1_224_000, length = 1_440_000)
        assertTrue(repository.entries(anime.id).single().read)
    }

    @Test
    fun `a new listing keeps progress, follow, mode and shared first pages, adds new entries and hides dropped ones (ADR 0015, 0028)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.setFollowed(id, true)
        repository.setReadingMode(id, GalleryReadingMode.VERTICAL)
        repository.setChaptersShareFirstPage(id)
        repository.recordProgress(id, "/c/2", position = 2, length = 2)
        assertEquals(1, repository.observeFollowed().first().single().unreadCount)

        now = 200L
        repository.store(series.copy(title = "Renamed"), listOf(SeriesEntry("/c/3", "Chapter 3"), SeriesEntry("/c/2", "Chapter 2 (v2)")))

        val stored = repository.series(id)!!
        assertEquals("Renamed", stored.series.title)
        assertTrue(stored.followed)
        assertEquals(GalleryReadingMode.VERTICAL, stored.readingMode)
        assertTrue(stored.chaptersShareFirstPage)
        assertEquals("/c/2", stored.lastOpenedEntry)
        val entries = repository.entries(id)
        assertEquals(listOf("/c/3", "/c/2"), entries.map { it.entry.address })
        assertEquals(listOf(200L, 100L), entries.map { it.firstSeenAtEpochMs })
        assertEquals("Chapter 2 (v2)", entries.last().entry.name)
        assertTrue(entries.last().read)
        val followed = repository.observeFollowed().first().single()
        assertEquals(1 to 2, followed.unreadCount to followed.entryCount)
    }

    @Test
    fun `a listing or details without a description, status or memo keep the stored ones, and entries their memos (ADR 0015)`() = runTest {
        val detailed = series.copy(description = "A synopsis.", status = SeriesStatus.COMPLETED)
        repository.store(detailed)
        assertEquals(detailed, repository.series(id)!!.series)

        repository.store(series.copy(title = "Renamed", memo = null))
        assertEquals(detailed.copy(title = "Renamed"), repository.series(id)!!.series)

        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2", memo = """{"id":2}"""), SeriesEntry("/c/1", "Chapter 1", memo = """{"id":1}""")))
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1", memo = """{"id":"1b"}""")))
        assertEquals(listOf("""{"id":2}""", """{"id":"1b"}"""), repository.entries(id).map { it.entry.memo })

        repository.store(series.copy(description = "Rewritten.", status = SeriesStatus.ON_HIATUS, memo = """{"slug":"b"}"""))
        assertEquals("Rewritten.", repository.series(id)!!.series.description)
        assertEquals(SeriesStatus.ON_HIATUS, repository.series(id)!!.series.status)
        assertEquals("""{"slug":"b"}""", repository.series(id)!!.series.memo)
    }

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
    fun `a dropped chapter that returns is neither new nor unread (ADR 0028)`() = runTest {
        val first = SeriesEntry("/c/1", "Chapter 1")
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), first))
        repository.recordProgress(id, "/c/2", position = 2, length = 2)

        assertEquals(emptyList<SeriesEntry>(), repository.store(series, listOf(first)))
        assertEquals(listOf("/c/1"), repository.entries(id).map { it.entry.address })

        assertEquals(emptyList<SeriesEntry>(), repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), first)))
        assertEquals(listOf(true, false), repository.entries(id).map { it.read })
    }

    @Test
    fun `a chapter that returns at a new address takes over its number's progress and is not new (ADR 0015, 0028)`() = runTest {
        val first = SeriesEntry("/c/1", "Chapter 1", number = 1f)
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2", number = 2f), first))
        repository.recordProgress(id, "/c/2", position = 3, length = 5)

        val reuploaded = SeriesEntry("/c/2-v2", "Chapter 2", number = 2f)
        val third = SeriesEntry("/c/3", "Chapter 3", number = 3f)
        assertEquals(listOf(third), repository.store(series, listOf(third, reuploaded, first)))

        val moved = repository.entries(id).single { it.entry.address == "/c/2-v2" }
        assertEquals(3, moved.position)
        assertEquals(5L, moved.length)
        assertEquals("/c/2-v2", repository.series(id)!!.lastOpenedEntry)

        repository.recordProgress(id, "/c/2-v2", position = 5, length = 5)
        val both = listOf(third, reuploaded, SeriesEntry("/c/2", "Chapter 2", number = 2f), first)
        assertEquals(emptyList<SeriesEntry>(), repository.store(series, both))
        assertEquals(listOf(3L, 5L), listOf("/c/2", "/c/2-v2").map { address -> repository.entries(id).single { it.entry.address == address }.position })
    }

    @Test
    fun `a listing that matches no stored chapter is a baseline with nothing new, and dropped chapters keep progress (ADR 0015, 0028)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.recordProgress(id, "/c/1", position = 3, length = 3)

        val relisted = listOf(SeriesEntry("/v2/3", "Chapter 3"), SeriesEntry("/v2/2", "Chapter 2"), SeriesEntry("/v2/1", "Chapter 1"))
        assertEquals(emptyList<SeriesEntry>(), repository.store(series, relisted))
        assertEquals(relisted.map { it.address }, repository.entries(id).map { it.entry.address })

        assertEquals(emptyList<SeriesEntry>(), repository.store(series, relisted + SeriesEntry("/c/1", "Chapter 1")))
        assertTrue(repository.entries(id).single { it.entry.address == "/c/1" }.read)
    }

    @Test
    fun `one address or moved chapter shared with the stored listing lets the chapters beyond it through as new (ADR 0015)`() = runTest {
        val first = SeriesEntry("/c/1", "Chapter 1", number = 1f)
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), first))

        val arrived = listOf(SeriesEntry("/v2/4", "Chapter 4"), SeriesEntry("/v2/3", "Chapter 3"))
        assertEquals(arrived, repository.store(series, arrived + first))

        val later = listOf(SeriesEntry("/v3/5", "Chapter 5"))
        assertEquals(later, repository.store(series, later + SeriesEntry("/v3/1", "Chapter 1", number = 1f)))
    }

    @Test
    fun `another group's release of a number, or one of several, is a new unread chapter (ADR 0015, 0028)`() = runTest {
        val read = SeriesEntry("/c/1-a", "Chapter 1", number = 1f, translatorGroup = "A")
        val prologue = SeriesEntry("/c/0", "Prologue")
        repository.store(series, listOf(read, prologue))
        repository.recordProgress(id, "/c/1-a", position = 4, length = 4)

        val arrived = listOf(
            SeriesEntry("/c/1-b", "Chapter 1", number = 1f, translatorGroup = "B"),
            SeriesEntry("/c/1-c", "Chapter 1", number = 1f, translatorGroup = "C"),
            SeriesEntry("/c/1-c2", "Chapter 1 v2", number = 1f, translatorGroup = "C"),
            SeriesEntry("/c/extra", "Extra"),
        )
        assertEquals(arrived, repository.store(series, arrived + prologue))
        assertEquals(List(5) { false }, repository.entries(id).map { it.read })
        assertEquals("/c/1-a", repository.series(id)!!.lastOpenedEntry)

        val other = id.copy(address = "/series/b")
        val anchor = SeriesEntry("/b/2", "Chapter 2", number = 2f)
        repository.store(series.copy(id = other), listOf(SeriesEntry("/b/1-a", "Chapter 1", number = 1f, translatorGroup = "A"), SeriesEntry("/b/extra", "Extra"), anchor))
        repository.setEntriesRead(other, listOf("/b/1-a", "/b/extra"), read = true)
        val replaced = listOf(SeriesEntry("/b/1-b", "Chapter 1", number = 1f, translatorGroup = "B"), SeriesEntry("/b/extra-2", "Extra"))
        assertEquals(replaced, repository.store(series.copy(id = other), replaced + anchor))
        assertEquals(listOf(false, false), replaced.map { repository.storedEntry(other, it.address)!!.read })
    }

    @Test
    fun `a kept address renumbered to a dropped chapter's number keeps that chapter's progress from a new address (ADR 0015)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2", number = 2f), SeriesEntry("/c/1", "Chapter 1", number = 1f)))
        repository.recordProgress(id, "/c/1", position = 3, length = 3)

        val added = SeriesEntry("/c/1-v2", "Chapter 1", number = 1f)
        assertEquals(listOf(added), repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 1", number = 1f), added)))
        assertEquals(listOf(false, false), repository.entries(id).map { it.read })
    }

    @Test
    fun `a release carried by two new or by two dropped chapters moves no progress (ADR 0015)`() = runTest {
        val prologue = SeriesEntry("/c/0", "Prologue")
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1", number = 1f), prologue))
        repository.recordProgress(id, "/c/1", position = 4, length = 4)

        val twoNew = listOf(SeriesEntry("/c/1-a", "Chapter 1", number = 1f), SeriesEntry("/c/1-b", "Chapter 1", number = 1f))
        assertEquals(twoNew, repository.store(series, twoNew + prologue))
        val third = SeriesEntry("/c/1-c", "Chapter 1", number = 1f)
        assertEquals(listOf(third), repository.store(series, listOf(third, prologue)))
        assertEquals(listOf(false, false), listOf(twoNew.first(), third).map { repository.storedEntry(id, it.address)!!.read })
    }

    @Test
    fun `storing entries alone leaves what is stored about the series as it is (ADR 0015)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1")))
        repository.store(series.copy(title = "Renamed", description = "A synopsis."))

        val second = SeriesEntry("/c/2", "Chapter 2")
        assertEquals(listOf(second), repository.storeEntries(id, listOf(second, SeriesEntry("/c/1", "Chapter 1"))))
        assertEquals(series.copy(title = "Renamed", description = "A synopsis."), repository.series(id)!!.series)
        assertEquals(emptyList<SeriesEntry>(), repository.storeEntries(id.copy(address = "/series/unknown"), listOf(second)))
    }

    @Test
    fun `a followed series' first listing reports only chapters dated after it was followed, less a day (ADR 0015)`() = runTest {
        val day = 24 * 60 * 60 * 1_000L
        val fresh = SeriesEntry("/c/3", "Chapter 3", uploadedAtEpochMs = 10 * day)
        val sameDay = SeriesEntry("/c/2", "Chapter 2", uploadedAtEpochMs = 9 * day + 1)
        val old = listOf(SeriesEntry("/c/1", "Chapter 1", uploadedAtEpochMs = day), SeriesEntry("/c/0", "Chapter 0"))
        repository.store(series)
        now = 10 * day
        repository.setFollowed(id, true)
        repository.storeEntries(id, emptyList())

        assertEquals(listOf(fresh, sameDay), repository.storeEntries(id, listOf(fresh, sameDay) + old))

        val unfollowed = Series(SeriesId(id.source, "/series/b"), "Unfollowed", language = "en")
        repository.store(unfollowed)
        assertEquals(emptyList<SeriesEntry>(), repository.storeEntries(unfollowed.id, listOf(fresh)))
    }

    @Test
    fun `an empty listing and a details-only store leave the entries alone (ADR 0028)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1")))

        repository.store(series, emptyList())
        repository.store(series.copy(author = "Other"))

        assertEquals(1, repository.entries(id).size)
        assertEquals("Other", repository.series(id)!!.series.author)
    }

    @Test
    fun `marking all chapters read or unread updates listed chapters and resets progress when unread`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.setFollowed(id, true)
        repository.recordProgress(id, "/c/1", position = 5, length = 10)

        repository.setAllRead(id, read = true)
        assertTrue(repository.entries(id).all { it.read })
        assertEquals(0, repository.observeFollowed().first().single().unreadCount)

        repository.setAllRead(id, read = false)
        assertTrue(repository.entries(id).none { it.read })
        assertTrue(repository.entries(id).all { it.position == 0L })
        assertNull(repository.series(id)!!.lastOpenedEntry)
        assertEquals(2, repository.observeFollowed().first().single().unreadCount)
    }

    @Test
    fun `setEntriesRead and restoreProgress update targeted chapters and preserve unrelated edits on undo`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/3", "Chapter 3"), SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.recordProgress(id, "/c/1", position = 4, length = 10)

        val restore = repository.setEntriesRead(id, listOf("/c/2", "/c/1"), read = true)
        assertEquals(listOf(false, true, true), repository.entries(id).map { it.read })

        repository.setEntriesRead(id, listOf("/c/3"), read = true)

        repository.restoreProgress(id, restore)
        val restored = repository.entries(id)
        assertEquals(listOf(true, false, false), restored.map { it.read })
        assertEquals(4L, restored.last().position)
        assertEquals("/c/1", repository.series(id)!!.lastOpenedEntry)

        val unreadRestore = repository.setEntriesRead(id, listOf("/c/1"), read = false)
        assertEquals(0L, repository.entries(id).last().position)
        assertNull(repository.series(id)!!.lastOpenedEntry)
        repository.restoreProgress(id, unreadRestore)
        assertEquals(4L, repository.entries(id).last().position)
        assertEquals("/c/1", repository.series(id)!!.lastOpenedEntry)

        val allUnreadRestore = repository.setAllRead(id, read = false)
        repository.recordProgress(id, "/c/3", position = 2, length = 8)
        repository.restoreProgress(id, allUnreadRestore)
        assertEquals("/c/3", repository.series(id)!!.lastOpenedEntry)
    }

    @Test
    fun `observeFollowed puts series with unread chapters before caught-up ones`() = runTest {
        val caughtUpId = SeriesId(id.source, "/series/alpha")
        val unreadId = SeriesId(id.source, "/series/zeta")
        repository.store(series.copy(id = caughtUpId, title = "Alpha"), listOf(SeriesEntry("/a/1", "Ch 1")))
        repository.store(series.copy(id = unreadId, title = "Zeta"), listOf(SeriesEntry("/z/2", "Ch 2"), SeriesEntry("/z/1", "Ch 1")))
        repository.setFollowed(caughtUpId, true)
        repository.setFollowed(unreadId, true)
        repository.setAllRead(caughtUpId, read = true)

        assertEquals(listOf("Zeta", "Alpha"), repository.observeFollowed().first().map { it.series.title })
    }

    @Test
    fun `the Following list says when a series was followed, read, last updated and whether it was started (ADR 0015)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2", uploadedAtEpochMs = 50L), SeriesEntry("/c/1", "Chapter 1", uploadedAtEpochMs = 20L)))
        now = 200L
        repository.setFollowed(id, true)
        repository.setFollowed(id, true)
        assertEquals(FollowedSeries(series, 2, followedAtEpochMs = 200L, lastUpdatedAtEpochMs = 50L, entryCount = 2), repository.observeFollowed().first().single())

        now = 300L
        repository.recordProgress(id, "/c/1", position = 1, length = 4)
        now = 400L
        repository.recordProgress(id, "/c/1", position = 1, length = 4)
        assertEquals(300L to true, repository.observeFollowed().first().single().let { it.lastReadAtEpochMs to it.started })
        now = 500L
        repository.recordProgress(id, "/c/1", position = 2, length = 4)
        assertEquals(500L, repository.observeFollowed().first().single().lastReadAtEpochMs)
        now = 600L
        repository.setAllRead(id, read = true)
        assertEquals(listOf(null, 500L), repository.entries(id).map { it.lastReadAtEpochMs })

        repository.setFollowed(id, false)
        assertNull(repository.series(id)!!.followedAtEpochMs)
    }

    @Test
    fun `the Following list's started flag agrees with hasProgress (ADR 0028)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1")))
        repository.setFollowed(id, true)
        val seen = mutableListOf<Pair<Boolean, Boolean>>()
        suspend fun record() {
            seen += repository.entries(id).any { it.hasProgress } to repository.observeFollowed().first().single().started
        }
        record()
        repository.recordProgress(id, "/c/1", position = 1, length = 4)
        record()
        repository.setAllRead(id, read = false)
        record()
        repository.setAllRead(id, read = true)
        record()

        assertEquals(listOf(false, true, false, true).map { it to it }, seen)
    }

    @Test
    fun `an entry without an upload date counts as updated when it was first seen (ADR 0015)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1", uploadedAtEpochMs = 20L)))
        repository.setFollowed(id, true)
        now = 500L
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))

        assertEquals(500L, repository.observeFollowed().first().single().lastUpdatedAtEpochMs)
    }

    @Test
    fun `a write that changes nothing does not wake series observers (ADR 0013)`() = runBlocking {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.setFollowed(id, true)
        repository.setReadingMode(id, GalleryReadingMode.VERTICAL)
        repository.setChaptersShareFirstPage(id)
        repository.setDownloadNewChapters(id, true)
        repository.setEntriesRead(id, listOf("/c/2"), read = true)
        repository.recordProgress(id, "/c/1", position = 2, length = 4)
        val dao = database.seriesDao()
        val wakes = Channel<Unit>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.IO) {
            merge(dao.observeSeries(id.source.id, id.address).map { }, dao.observeEntries(id.source.id, id.address).map { }).collect(wakes::send)
        }
        repeat(2) { withTimeout(UPDATE_TIMEOUT_MS) { wakes.receive() } }

        repository.recordProgress(id, "/c/1", position = 2, length = 4)
        repository.setFollowed(id, true)
        repository.setReadingMode(id, GalleryReadingMode.VERTICAL)
        repository.setChaptersShareFirstPage(id)
        repository.setDownloadNewChapters(id, true)
        repository.setEntriesRead(id, listOf("/c/2"), read = true)
        delay(QUIET_MS)
        assertTrue(wakes.isEmpty)

        repository.setAllRead(id, read = true)
        withTimeout(UPDATE_TIMEOUT_MS) { wakes.receive() }
        delay(QUIET_MS)
        while (wakes.tryReceive().isSuccess) Unit
        repository.setAllRead(id, read = true)
        delay(QUIET_MS)
        assertTrue(wakes.isEmpty)

        repository.setAllRead(id, read = false)
        withTimeout(UPDATE_TIMEOUT_MS) { wakes.receive() }
        delay(QUIET_MS)
        while (wakes.tryReceive().isSuccess) Unit
        repository.setAllRead(id, read = false)
        repository.setEntriesRead(id, listOf("/c/2"), read = false)
        repository.restoreProgress(id, EntryProgressRestore(entries = repository.entries(id)))
        delay(QUIET_MS)
        assertTrue(wakes.isEmpty)
        watching.cancel()
    }

    @Test
    fun `entry progress does not wake the has-followed query (ADR 0013)`() = runBlocking {
        val queries = ConcurrentLinkedQueue<String>()
        val logged = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
            .setQueryCallback({ sql, _ -> queries += sql }, Runnable::run).build()
        val repository = RoomSeriesRepository(logged) { now }
        repository.store(series, listOf(SeriesEntry("/c/1", "Chapter 1")))
        repository.setFollowed(id, true)
        repository.recordProgress(id, "/c/1", position = 1, length = 4)
        val wakes = Channel<Boolean>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.IO) { repository.observeHasFollowed().collect(wakes::send) }
        assertTrue(withTimeout(UPDATE_TIMEOUT_MS) { wakes.receive() })
        delay(QUIET_MS)
        queries.clear()

        repository.recordProgress(id, "/c/1", position = 2, length = 4)
        repository.recordProgress(id, "/c/1", position = 4, length = 4)
        delay(QUIET_MS)
        assertEquals(emptyList<String>(), queries.filter { it.trimStart().startsWith("SELECT", ignoreCase = true) && "followed" in it })
        assertTrue(wakes.isEmpty)

        repository.setFollowed(id, false)
        assertFalse(withTimeout(UPDATE_TIMEOUT_MS) { wakes.receive() })
        watching.cancel()
        logged.close()
    }

    @Test
    fun `observing a series that is not stored emits null (ADR 0013)`() = runTest {
        assertNull(repository.observeSeries(SeriesId(id.source, "/series/missing")).first())
    }

    @Test
    fun `a dropped newer chapter no longer counts as the series' last update (ADR 0015)`() = runTest {
        val older = SeriesEntry("/c/1", "Chapter 1", uploadedAtEpochMs = 20L)
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2", uploadedAtEpochMs = 50L), older))
        repository.setFollowed(id, true)
        repository.storeEntries(id, listOf(older))

        assertEquals(20L, repository.observeFollowed().first().single().lastUpdatedAtEpochMs)
    }

    @Test
    fun `progress on a chapter the source dropped is still recorded (ADR 0015)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.storeEntries(id, listOf(SeriesEntry("/c/2", "Chapter 2")))

        repository.recordProgress(id, "/c/1", position = 3, length = 4)

        assertEquals("/c/1", repository.series(id)!!.lastOpenedEntry)
        assertEquals(3L, repository.storedEntry(id, "/c/1")!!.position)
    }

    @Test
    fun `a first listing stored after the follow stamps the entries it holds back with the follow time (ADR 0250)`() = runTest {
        repository.store(series)
        repository.setFollowed(id, true)
        now = 500L

        val announced = repository.storeEntries(id, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))

        assertTrue(announced.isEmpty())
        assertEquals(listOf(100L, 100L), repository.entries(id).map { it.firstSeenAtEpochMs })
    }

    @Test
    fun `a relisting where every address is new is held back and stamped with the earliest known arrival (ADR 0250)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        now = 300L
        repository.store(series, listOf(SeriesEntry("/c/3", "Chapter 3"), SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        now = 900L

        val announced = repository.storeEntries(id, listOf(SeriesEntry("/v2/2", "Chapter 2"), SeriesEntry("/v2/1", "Chapter 1")))

        assertTrue(announced.isEmpty())
        assertEquals(listOf(100L, 100L), repository.entries(id).filter { it.entry.address.startsWith("/v2") }.map { it.firstSeenAtEpochMs })
    }

    @Test
    fun `a chapter the source stops listing keeps its stamp and its read count in the check inputs (ADR 0250)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.setFollowed(id, true)
        repository.recordProgress(id, "/c/1", position = 2, length = 2)
        val before = repository.observeCheckInputs().first().single()

        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2")))

        val after = repository.observeCheckInputs().first().single()
        assertEquals(before.readCount, after.readCount)
        assertEquals(2, after.arrivals.size)
        assertEquals(1, after.arrivals.count { !it.read })
    }

    @Test
    fun `the check inputs and ids of followed series come from narrow queries and ignore unfollowed ones (ADR 0013)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        val other = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/b"), "Other")
        repository.store(other, listOf(SeriesEntry("/o/1", "One")))
        repository.setFollowed(id, true)
        repository.recordProgress(id, "/c/1", position = 2, length = 2)

        assertEquals(listOf(id), repository.observeFollowedIds().first())
        val input = repository.observeCheckInputs().first().single()
        assertEquals("Series", input.title)
        assertEquals(1, input.readCount)
        assertEquals(listOf(100L to false, 100L to true), input.arrivals.map { it.firstSeenAtEpochMs to it.read }.sortedBy { it.second })
    }

    @Test
    fun `resumable is the newest read series with an unread entry, followed or not (ADR 0248)`() = runTest {
        val other = Series(SeriesId(id.source, "/series/b"), "Other")
        repository.store(series, listOf(SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        repository.store(other, listOf(SeriesEntry("/d/1", "One")))
        assertNull(repository.observeResumable().first())

        now = 200L
        repository.recordProgress(id, "/c/1", position = 3, length = 9)
        assertEquals("/c/1", repository.observeResumable().first()?.entry?.entry?.address)

        now = 300L
        repository.setEntriesRead(id, listOf("/c/1"), read = true)
        repository.recordProgress(id, "/c/1", position = 9, length = 9)
        val next = repository.observeResumable().first()
        assertEquals("/c/2", next?.entry?.entry?.address)
        assertFalse(repository.series(id)!!.followed)

        repository.setEntriesRead(id, listOf("/c/2"), read = true)
        assertNull(repository.observeResumable().first())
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
        assertEquals("/series/a", repository.observeResumable().first()?.series?.id?.address)

        repository.storeEntries(id, listOf(SeriesEntry("/c/2", "Chapter 2")))
        val resumable = repository.observeResumable().first()
        assertEquals("/series/b", resumable?.series?.id?.address)
        assertEquals(200L, resumable?.lastReadAtEpochMs)
    }

    @Test
    fun `resuming follows the newest opened chapter and reports the last read time (ADR 0248)`() = runTest {
        repository.store(series, listOf(SeriesEntry("/c/3", "Chapter 3"), SeriesEntry("/c/2", "Chapter 2"), SeriesEntry("/c/1", "Chapter 1")))
        now = 200L
        repository.recordProgress(id, "/c/1", position = 3, length = 9)
        assertEquals("/c/1", repository.observeResumable().first()?.entry?.entry?.address)
        now = 300L
        repository.setEntriesRead(id, listOf("/c/1"), read = true)
        repository.recordProgress(id, "/c/2", position = 2, length = 9)
        assertEquals("/c/2", repository.observeResumable().first()?.entry?.entry?.address)
        assertEquals(300L, repository.observeLastReadAt().first())
    }
}

private const val UPDATE_TIMEOUT_MS = 5_000L
private const val QUIET_MS = 500L
