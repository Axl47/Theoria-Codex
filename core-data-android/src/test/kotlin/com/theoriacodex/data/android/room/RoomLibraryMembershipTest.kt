package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.data.repository.LibraryPost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomLibraryMembershipTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private var now = 1_000L
    private val library = RoomCodexLikesRepository(database = database, clock = { now++ })
    private val signatures = RoomVisualSignatureRepository(database)

    @After fun close() = database.close()

    @Test fun `Library search and the picture scope admit the same posts for the active profile (ADR 0244, 0245)`() = runTest {
        val me = DEFAULT_MAIN_PROFILE_ID
        val likes = ProfileLibraryIds.likes(me)
        val own = ProfileLibraryIds.codex(me, "mine")
        val restoredVirtual = "${ProfileLibraryIds.VIRTUAL_CODEX_PREFIX}recent"
        val theirs = ProfileLibraryIds.codex("other", "theirs")
        listOf(own, "legacy", restoredVirtual, theirs).forEach { library.ensureCodex(it, it) }
        library.addItems(own, listOf(post("saved")))
        library.addItems("legacy", listOf(post("legacy")))
        library.addItems(restoredVirtual, listOf(post("virtual")))
        library.addItems(theirs, listOf(post("theirs")))
        library.toggleLikeAndSyncSystemCodex(me, likes, "Likes", post("liked"), emptyList())
        library.toggleLikeAndSyncSystemCodex(me, likes, "Likes", post("like-kept"), emptyList())
        library.removeItems(likes, setOf(id("like-kept")))
        library.toggleLikeAndSyncSystemCodex("other", ProfileLibraryIds.likes("other"), "Likes", post("their-like"), emptyList())
        val all = listOf("saved", "legacy", "virtual", "theirs", "liked", "like-kept", "their-like")
        signatures.putHashes(all.associate { id(it) to 7L })

        val scope = ProfileLibraryIds.libraryScope(me, library.observeCodices().first().map { it.codexId })
        val searched = library.observeLibrary(scope).first().associateBy { it.post.id.sourcePostId }
        val scanned = signatures.librarySignatures(scope, null, afterRowId = 0, limit = 100).rows.map { it.postId.sourcePostId }.toSet()

        val expected = setOf("saved", "legacy", "liked", "like-kept")
        assertEquals(expected, searched.keys)
        assertEquals(expected, scanned)
    }

    @Test fun `Library search follows likes alone and dates a liked-only post by its like (ADR 0244)`() = runBlocking {
        val me = DEFAULT_MAIN_PROFILE_ID
        val likes = ProfileLibraryIds.likes(me)
        library.toggleLikeAndSyncSystemCodex("other", ProfileLibraryIds.likes("other"), "Likes", post("shared"), emptyList())
        val scope = ProfileLibraryIds.libraryScope(me, emptyList())
        val updates = Channel<Map<String, LibraryPost>>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.IO) {
            library.observeLibrary(scope).collect { rows -> updates.send(rows.associateBy { it.post.id.sourcePostId }) }
        }
        suspend fun next() = withTimeout(UPDATE_TIMEOUT_MS) { updates.receive() }

        assertEquals(emptySet<String>(), next().keys)
        library.toggleLikeAndSyncSystemCodex(me, likes, "Likes", post("shared"), emptyList())
        var shown = next()
        while (shown.isEmpty()) shown = next()
        library.removeItems(likes, setOf(id("shared")))
        val likedAt = database.query("SELECT liked_at_epoch_ms FROM liked_posts WHERE profile_id = ? AND source_post_id = 'shared'", arrayOf(me))
            .use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }
        var kept = next()
        while (kept.getValue("shared").firstSavedAtEpochMs != likedAt) kept = next()
        assertEquals(likedAt, kept.getValue("shared").lastSavedAtEpochMs)
        library.toggleLikeAndSyncSystemCodex(me, likes, "Likes", post("shared"), emptyList())
        var unliked = next()
        while (unliked.isNotEmpty()) unliked = next()
        watching.cancel()
    }

    private fun id(value: String) = PostId(SourceKey.PIXIV, value)

    private fun post(value: String) = Post(
        id = id(value), preview = ImageRef("https://example.com/$value.jpg", null, "image/jpeg"), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private companion object {
        const val UPDATE_TIMEOUT_MS = 10_000L
    }
}
