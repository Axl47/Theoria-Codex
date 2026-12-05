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
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun `library search sees every membership and post change with each post's first and last save (ADR 0243)`() = runBlocking {
        val repository = repository()
        val first = repository.createCodex("First")
        val second = repository.createCodex("Second")
        repository.addItem(first.codexId, post("x"))
        repository.addItem(first.codexId, post("y"))
        val updates = Channel<List<LibraryPost>>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.IO) { repository.observeLibrary(setOf(first.codexId, second.codexId)).collect(updates::send) }
        suspend fun next() = withTimeout(UPDATE_TIMEOUT_MS) { updates.receive() }.associateBy { it.post.id.sourcePostId }

        val start = next()
        assertEquals(start.getValue("x").firstSavedAtEpochMs, start.getValue("x").lastSavedAtEpochMs)
        repository.addItem(second.codexId, post("x"))
        val saved = next()
        assertEquals(start.getValue("x").firstSavedAtEpochMs, saved.getValue("x").firstSavedAtEpochMs)
        assertTrue(saved.getValue("x").lastSavedAtEpochMs > saved.getValue("y").lastSavedAtEpochMs)
        repository.updatePost(post("y").copy(title = "edited"))
        assertEquals("edited", next().getValue("y").post.title)
        repository.removeItems(first.codexId, setOf(post("x").id))
        val moved = next().getValue("x")
        assertEquals(saved.getValue("x").lastSavedAtEpochMs, moved.firstSavedAtEpochMs)
        repository.removeItems(second.codexId, setOf(post("x").id))
        assertEquals(setOf("y"), next().keys)
        watching.cancel()
    }

    private fun repository() = RoomCodexLikesRepository(database = database, clock = { now++ }, newId = { "codex-${id++}" })

    private fun post(id: String): Post {
        val image = ImageRef("https://example.com/$id.jpg", null, "image/jpeg")
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = image, full = image, pageUrl = "https://example.com/post/$id",
            width = 100, height = 100, canonicalTags = listOf("landscape"), rawTags = listOf("landscape"),
            authorName = "artist", createdAtEpochMs = 1L,
        )
    }

    private companion object {
        const val UPDATE_TIMEOUT_MS = 5_000L
    }
}
