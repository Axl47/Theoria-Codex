package com.theoriacodex.app.checks

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.series.SERIES_NOTIFICATION_ID
import com.theoriacodex.data.android.room.RoomSeriesRepository
import com.theoriacodex.data.android.room.TheoriaRoomDatabase
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.UnitAlerts
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.data.repository.continueChapter
import com.theoriacodex.data.repository.readingChapters
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ChapterCopyArrivalsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val database = Room.inMemoryDatabaseBuilder(context, TheoriaRoomDatabase::class.java).allowMainThreadQueries().build()
    private var now = 50L
    private val repository = RoomSeriesRepository(database) { now }
    private val uiRestore = InMemoryUiRestoreRepository()
    private val alerts = UnitAlerts(uiRestore)
    private val pass = AnnouncePass(SystemUnitNotifier(context), alerts, { units(it) }, repository, InMemorySettingsRepository(), uiRestore)
    private val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a")
    private val series = Series(id, "Series")
    private val four = SeriesEntry("/c/4", "Chapter 4", 4f, "X")
    private val fiveX = SeriesEntry("/c/5x", "Chapter 5", 5f, "X")
    private val fiveY = SeriesEntry("/c/5y", "Chapter 5", 5f, "Y")

    @After fun close() = database.close()

    private suspend fun units(current: Map<CheckUnitId, UnitAlert>) =
        buildUnits(repository.observeCheckInputs().first(), emptyList(), emptyList(), emptyList(), SavedSearchNewPosts(), current)

    private suspend fun follow() {
        repository.store(series, listOf(four))
        repository.setFollowed(id, true)
        alerts.sync(units(emptyMap()).units, 60L)
    }

    private fun shown() = manager.activeNotifications.filter { it.id == SERIES_NOTIFICATION_ID }
        .map { it.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString() }

    @Test
    fun `a copy that arrives later and outlives the first is announced once, at the first copy's arrival, and never again (ADR 0291)`() = runBlocking {
        follow()
        now = 100L
        assertEquals(listOf(fiveX), repository.store(series, listOf(fiveX, four)))
        now = 200L
        assertEquals(emptyList<SeriesEntry>(), repository.store(series, listOf(fiveX, fiveY, four)))
        assertEquals(100L, repository.storedEntry(id, fiveY.address)?.firstSeenAtEpochMs)
        repository.store(series, listOf(fiveY, four))

        pass.run(now)
        val first = shown()
        manager.cancelAll()
        repository.store(series, listOf(fiveY, four))
        pass.run(now)

        assertEquals(listOf("Chapter 5"), first)
        assertEquals(emptyList<String>(), shown())
    }

    @Test
    fun `copies stored with their own arrivals are announced once, at the first one's arrival, after the source drops it (ADR 0291)`() = runBlocking {
        repository.store(series, listOf(four))
        repository.setFollowed(id, true)
        alerts.sync(units(emptyMap()).units, 50L)
        now = 100L
        repository.store(series, listOf(fiveX, four))
        now = 200L
        repository.store(series, listOf(fiveX, fiveY, four))
        database.openHelper.writableDatabase.execSQL("UPDATE series_entries SET first_seen_at_epoch_ms = 200 WHERE address = '${fiveY.address}'")
        repository.store(series, listOf(fiveY, four))
        assertEquals(100L, units(alerts.observe().first()).units.single().unannouncedThrough)

        pass.run(now)
        val first = shown()
        manager.cancelAll()
        pass.run(now)
        val again = shown()
        now = 300L
        repository.store(series, listOf(SeriesEntry("/c/6y", "Chapter 6", 6f, "Y"), fiveY, four))
        pass.run(now)

        assertEquals(listOf("Chapter 5"), first)
        assertEquals(emptyList<String>(), again)
        assertEquals(listOf("Chapter 6"), shown())
    }

    @Test
    fun `a refresh that swaps one group's copy for another's returns nothing new, so nothing is auto-downloaded (ADR 0291)`() = runBlocking {
        follow()
        now = 100L
        repository.store(series, listOf(fiveX, four))
        now = 200L

        assertEquals(emptyList<SeriesEntry>(), repository.storeEntries(id, listOf(fiveY, four)))
        assertEquals(-1, repository.storedEntry(id, fiveX.address)?.sourceOrder)
        assertEquals(100L, repository.storedEntry(id, fiveY.address)?.firstSeenAtEpochMs)
    }

    @Test
    fun `a moved copy read in one group leaves one chapter, nothing fresh and the read count unchanged (ADR 0291)`() = runBlocking {
        follow()
        now = 100L
        repository.store(series, listOf(fiveX, fiveY, four))
        repository.setEntriesRead(id, listOf(fiveX.address, four.address), read = true)
        val before = repository.observeCheckInputs().first().single()
        val movedX = fiveX.copy(address = "/v2/5x")
        now = 200L

        repository.store(series, listOf(movedX, fiveY, four))

        assertTrue(repository.storedEntry(id, movedX.address)!!.read)
        assertEquals(listOf(4f, 5f), repository.entries(id).readingChapters(repository.series(id)!!).map { it.entry.entry.number })
        assertEquals(0, units(alerts.observe().first()).units.single().unread)
        assertEquals(before.readCount, repository.observeCheckInputs().first().single().readCount)
    }

    @Test
    fun `a preferred group's later copy becomes the reading copy without a notice, unless another copy is already downloaded (ADR 0291)`() = runBlocking {
        follow()
        repository.setEntriesRead(id, listOf(four.address), read = true)
        repository.setPreferredGroup(id, "Y")
        now = 100L
        repository.store(series, listOf(fiveX, four))
        pass.run(now)
        manager.cancelAll()
        now = 200L

        assertEquals(emptyList<SeriesEntry>(), repository.store(series, listOf(fiveX, fiveY, four)))
        pass.run(now)

        val stored = repository.series(id)!!
        val entries = repository.entries(id)
        assertEquals(emptyList<String>(), shown())
        assertEquals(fiveY.address, continueChapter(stored, entries)?.entry?.entry?.address)
        assertEquals(fiveX.address, continueChapter(stored, entries, present = setOf(fiveX.address))?.entry?.entry?.address)
    }
}
