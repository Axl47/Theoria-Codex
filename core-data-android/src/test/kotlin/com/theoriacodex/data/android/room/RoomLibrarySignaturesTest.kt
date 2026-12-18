package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.data.repository.PictureVision
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(VisionCommit::class)
@RunWith(RobolectricTestRunner::class)
class RoomLibrarySignaturesTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private val library = RoomCodexLikesRepository(database)
    private val signatures = RoomVisualSignatureRepository(database)

    @After fun close() = database.close()

    @Test fun `a profile's Library is its own Codices and likes, each post once, hashes whatever the model (ADR 0245)`() = runTest {
        library.ensureCodex("mine", "Mine")
        library.ensureCodex("also-mine", "Also mine")
        library.ensureCodex("theirs", "Theirs")
        library.addItems("mine", listOf(post("twice"), post("old-model"), post("unreadable"), post("unhashed")))
        library.addItems("also-mine", listOf(post("twice")))
        library.addItems("theirs", listOf(post("theirs")))
        library.toggleLikeAndSyncSystemCodex("me", "likes-me", "Likes", post("liked"), emptyList())
        library.removeItems("likes-me", setOf(id("liked")))
        library.toggleLikeAndSyncSystemCodex("other", "likes-other", "Likes", post("their-like"), emptyList())
        signatures.putHashes(listOf("twice", "old-model", "theirs", "liked", "their-like").associate { id(it) to 9L })
        signatures.putVision(
            listOf(
                vision("twice", "m2"), vision("old-model", "m1"), vision("unreadable", "m2", embedding = null), vision("unhashed", "m2"),
                vision("theirs", "m2"), vision("liked", "m2"), vision("their-like", "m2"),
            ),
        )

        val rows = signatures.librarySignatures(LibraryScope("me", setOf("mine", "also-mine")), "m2", afterRowId = 0, limit = 100).rows

        assertEquals(listOf("twice", "old-model", "liked", "unhashed"), rows.map { it.postId.sourcePostId })
        assertNull(rows.single { it.postId == id("old-model") }.embedding)
        assertEquals(9L, rows.single { it.postId == id("old-model") }.hash)
        assertNull(rows.single { it.postId == id("unhashed") }.hash)
        assertArrayEquals(EMBEDDING, rows.single { it.postId == id("liked") }.embedding)
    }

    @Test fun `pages continue after the last row, past a row of an unknown source, and together list every row once (ADR 0245)`() = runTest {
        library.ensureCodex("mine", "Mine")
        val names = (1..7).map { "p$it" }
        library.addItems("mine", names.map(::post))
        signatures.putHashes(names.associate { id(it) to 1L })
        database.openHelper.writableDatabase.apply {
            execSQL("PRAGMA foreign_keys = OFF")
            listOf("posts", "post_visual_signatures", "codex_items").forEach { execSQL("UPDATE $it SET source = 'retired' WHERE source_post_id = 'p3'") }
        }
        val scope = LibraryScope("me", setOf("mine"))

        val read = buildList {
            var after: Long? = 0L
            while (after != null) {
                val page = signatures.librarySignatures(scope, "m", after, limit = 3)
                addAll(page.rows.map { it.postId.sourcePostId })
                after = page.next
            }
        }

        assertEquals(names - "p3", read)
    }

    @Test fun `Codex rows come once per membership with the Codex they belong to (ADR 0245)`() = runTest {
        library.ensureCodex("a", "A")
        library.ensureCodex("b", "B")
        library.ensureCodex("c", "C")
        library.addItems("a", listOf(post("shared"), post("old-model")))
        library.addItems("b", listOf(post("shared")))
        library.addItems("c", listOf(post("elsewhere")))
        signatures.putVision(listOf(vision("shared", "m2"), vision("old-model", "m1"), vision("elsewhere", "m2")))
        signatures.putHashes(mapOf(id("old-model") to 3L))

        val rows = signatures.codexSignatures(setOf("a", "b"), "m2", afterRowId = 0, limit = 100).rows

        assertEquals(setOf("a" to "shared", "b" to "shared", "a" to "old-model"), rows.map { it.codexId to it.postId.sourcePostId }.toSet())
        assertNull(rows.single { it.postId == id("old-model") }.embedding)
    }

    @Test fun `a stored signature says whether the current model already looked at the post (ADR 0245)`() = runTest {
        library.ensureCodex("mine", "Mine")
        library.addItems("mine", listOf(post("seen"), post("unreadable"), post("old")))
        signatures.putVision(listOf(vision("seen", "m2"), vision("unreadable", "m2", embedding = null), vision("old", "m1")))

        assertArrayEquals(EMBEDDING, signatures.signature(id("seen"), "m2")?.embedding)
        assertTrue(signatures.signature(id("unreadable"), "m2")!!.analysed)
        assertNull(signatures.signature(id("unreadable"), "m2")!!.embedding)
        assertFalse(signatures.signature(id("old"), "m2")!!.analysed)
        assertNull(signatures.signature(id("old"), "m2")!!.embedding)
        assertNull(signatures.signature(id("missing"), "m2"))
    }

    @Test fun `a saved post is a gallery by its stored page count or unknown length, and an unknown post is not (ADR 0006, 0245)`() = runTest {
        library.ensureCodex("mine", "Mine")
        library.addItems("mine", listOf(post("gallery").copy(mediaCount = 24), post("listed").copy(galleryLengthUnknown = true), post("single")))

        assertTrue(signatures.isGallery(id("gallery")))
        assertTrue(signatures.isGallery(id("listed")))
        assertFalse(signatures.isGallery(id("single")))
        assertFalse(signatures.isGallery(id("missing")))
    }

    private fun vision(post: String, model: String, embedding: ByteArray? = EMBEDDING) =
        PictureVision(id(post), model, embedding, tags = emptyList())

    private fun id(value: String) = PostId(SourceKey.PIXIV, value)

    private fun post(value: String) = Post(
        id = id(value), preview = ImageRef("https://example.com/$value.jpg", null, "image/jpeg"), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private companion object {
        val EMBEDDING = byteArrayOf(1, 2, 0, 0, -128, 63)
    }
}
