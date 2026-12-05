package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomLibraryReadTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private var now = 100L
    private var id = 0

    @After fun tearDown() = database.close()

    @Test
    fun `library search rereads on membership and on each visit, not on payload writes, with each post's first and last save (ADR 0243)`() = runBlocking {
        val repository = repository()
        val first = repository.createCodex("First")
        val second = repository.createCodex("Second")
        val x = post("x")
        val y = post("y")
        val otherX = post("x", SourceKey.DANBOORU)
        repository.addItem(first.codexId, x)
        repository.addItem(first.codexId, y)
        repository.addItem(second.codexId, otherX)
        val updates = Channel<List<LibraryPost>>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.IO) { repository.observeLibrary(setOf(first.codexId, second.codexId)).collect(updates::send) }
        suspend fun next(): Map<PostId, LibraryPost> {
            val rows = withTimeout(UPDATE_TIMEOUT_MS) { updates.receive() }
            assertEquals(rows.size, rows.map { it.post.id }.toSet().size)
            return rows.associateBy { it.post.id }
        }

        val start = next()
        assertEquals(setOf(x.id, y.id, otherX.id), start.keys)
        assertEquals(start.getValue(x.id).firstSavedAtEpochMs, start.getValue(x.id).lastSavedAtEpochMs)
        repository.addItem(second.codexId, x)
        val saved = next()
        assertEquals(start.getValue(x.id).firstSavedAtEpochMs, saved.getValue(x.id).firstSavedAtEpochMs)
        assertTrue(saved.getValue(x.id).lastSavedAtEpochMs > saved.getValue(otherX.id).lastSavedAtEpochMs)
        repository.updatePost(y.copy(title = "edited"))
        assertNull(withTimeoutOrNull(QUIET_MS) { updates.receive() })
        val revisit = repository.observeLibrary(setOf(first.codexId, second.codexId)).first()
        assertEquals("edited", revisit.single { it.post.id == y.id }.post.title)
        repository.removeItems(first.codexId, setOf(x.id))
        val moved = next()
        assertEquals("edited", moved.getValue(y.id).post.title)
        assertEquals(saved.getValue(x.id).lastSavedAtEpochMs, moved.getValue(x.id).firstSavedAtEpochMs)
        repository.removeItems(second.codexId, setOf(x.id))
        assertEquals(setOf(y.id, otherX.id), next().keys)
        watching.cancel()
    }

    private fun repository() = RoomCodexLikesRepository(database = database, clock = { now++ }, newId = { "codex-${id++}" })

    private fun post(id: String, source: SourceKey = SourceKey.PIXIV): Post {
        val image = ImageRef("https://example.com/$id.jpg", null, "image/jpeg")
        return Post(
            id = PostId(source, id), preview = image, full = image, pageUrl = "https://example.com/post/$id",
            width = 100, height = 100, canonicalTags = listOf("landscape"), rawTags = listOf("landscape"),
            authorName = "artist", createdAtEpochMs = 1L,
        )
    }

    private companion object {
        const val UPDATE_TIMEOUT_MS = 5_000L
        const val QUIET_MS = 500L
    }
}
