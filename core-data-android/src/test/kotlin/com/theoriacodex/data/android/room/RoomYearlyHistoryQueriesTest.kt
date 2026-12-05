package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomYearlyHistoryQueriesTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private var now = 1_000L
    private var nextId = 0
    private val codices = RoomCodexLikesRepository(database = database, clock = { now }, newId = { "codex-${nextId++}" })
    private val series = RoomSeriesRepository(database) { now }

    @After fun close() = database.close()

    @Test
    fun `codex items across several codices come back oldest save first and skip other codices`() = runTest {
        val first = codices.createCodex("First")
        val second = codices.createCodex("Second")
        val other = codices.createCodex("Other")
        now = 300L
        codices.addItem(first.codexId, post("a"))
        now = 100L
        codices.addItem(second.codexId, post("b"))
        codices.addItem(other.codexId, post("c"))
        now = 200L
        codices.addItem(second.codexId, post("a"))

        val items = codices.codexItems(setOf(first.codexId, second.codexId))

        assertEquals(
            listOf(
                CodexItem(second.codexId, PostId(SourceKey.PIXIV, "b"), 100L),
                CodexItem(second.codexId, PostId(SourceKey.PIXIV, "a"), 200L),
                CodexItem(first.codexId, PostId(SourceKey.PIXIV, "a"), 300L),
            ),
            items,
        )
        assertTrue(codices.codexItems(emptySet()).isEmpty())
    }

    @Test
    fun `read entries in the range count delisted chapters and skip unread or out of range ones`() = runTest {
        val manga = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/a"), "Manga", genres = listOf("Action"))
        val anime = Series(SeriesId(SourceKey.parseOrThrow("custom_aniyomi_2"), "/series/b"), "Anime")
        val idle = Series(SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/series/c"), "Idle")
        series.store(manga, (1..5).map { SeriesEntry("/c/$it", "Chapter $it") })
        series.store(anime, listOf(SeriesEntry("/e/1", "Episode 1")))
        series.store(idle, listOf(SeriesEntry("/c/1", "Chapter 1")))

        readAt(manga.id, "/c/1", START - 1)
        readAt(manga.id, "/c/2", START)
        readAt(manga.id, "/c/3", END - 1)
        readAt(manga.id, "/c/4", END)
        now = START + 10
        series.recordProgress(manga.id, "/c/5", position = 2, length = 9)
        now = START + 20
        series.recordProgress(anime.id, "/e/1", position = 1_000, length = 1_000)
        readAt(idle.id, "/c/1", START - 50)
        series.store(manga, (1..2).map { SeriesEntry("/c/$it", "Chapter $it") } + SeriesEntry("/c/4", "Chapter 4") + SeriesEntry("/c/5", "Chapter 5"))

        val activity = series.seriesActivityInRange(START, END).associateBy { it.series.series.id }

        assertEquals(setOf(manga.id, anime.id), activity.keys)
        val mangaEntries = activity.getValue(manga.id).readEntriesInYear
        assertEquals(listOf("/c/2", "/c/3"), mangaEntries.map { it.entry.address })
        assertEquals(NOT_LISTED, mangaEntries.single { it.entry.address == "/c/3" }.sourceOrder)
        assertEquals(listOf("Action"), activity.getValue(manga.id).series.series.genres)
        assertEquals(listOf("/e/1"), activity.getValue(anime.id).readEntriesInYear.map { it.entry.address })
        assertEquals(
            listOf(START - 50, START - 1, START, START + 20, END - 1, END),
            series.observeReadActivityTimestamps().first(),
        )

        series.setEntriesRead(idle.id, listOf("/c/1"), read = false)

        assertEquals(
            listOf(START - 1, START, START + 20, END - 1, END),
            series.observeReadActivityTimestamps().first(),
        )
    }

    private suspend fun readAt(id: SeriesId, address: String, at: Long) {
        now = at
        series.recordProgress(id, address, position = 9, length = 9)
    }

    private companion object {
        const val START = 1_000_000L
        const val END = 2_000_000L
    }
}

private fun post(id: String): Post = Post(
    id = PostId(SourceKey.PIXIV, id),
    preview = ImageRef("https://example.com/$id.jpg", null, "image/jpeg"),
    full = null,
    pageUrl = null,
    width = null,
    height = null,
    canonicalTags = emptyList(),
    rawTags = emptyList(),
    authorName = null,
    createdAtEpochMs = null,
)
