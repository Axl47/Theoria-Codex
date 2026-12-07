package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.DescriptionProgress
import com.theoriacodex.data.repository.DescriptionVector
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(VisionCommit::class)
@RunWith(RobolectricTestRunner::class)
class RoomDescriptionVectorsTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
        .allowMainThreadQueries().build()
    private val library = RoomCodexLikesRepository(database)
    private val signatures = RoomVisualSignatureRepository(database)
    private val vectors = RoomDescriptionVectorRepository(database)

    @After fun close() = database.close()

    @Test fun `posts still to describe are every Library post without a row for this model, except recently failed previews, which are not counted as waiting either`() = runTest {
        library.ensureCodex("mine", "Mine")
        library.addItems("mine", listOf("done", "unanalysable", "old-model", "failed", "fresh").map(::post))
        library.toggleLikeAndSyncSystemCodex("other", "likes-other", "Likes", post("their-like"), emptyList())
        vectors.putDescriptions(listOf(vector("done", "m2"), vector("unanalysable", "m2", null), vector("old-model", "m1")))
        signatures.failPreviews(listOf(id("failed")))

        val missing = vectors.libraryPostsWithoutDescription("m2", limit = 10).map { it.id.sourcePostId }

        assertEquals(setOf("old-model", "fresh", "their-like"), missing.toSet())
        assertEquals(1, vectors.libraryPostsWithoutDescription("m2", limit = 10, skip = 2).size)
        assertEquals(2, vectors.undescribed(LibraryScope("me", setOf("mine")), "m2"))
    }

    @Test fun `a profile reads only its own Library's vectors for this model, page by page, and counts what is not described yet`() = runTest {
        library.ensureCodex("mine", "Mine")
        library.ensureCodex("theirs", "Theirs")
        library.addItems("mine", listOf("a", "b", "c", "blank", "old", "todo").map(::post))
        library.addItems("theirs", listOf(post("theirs")))
        vectors.putDescriptions(
            listOf(vector("a", "m"), vector("b", "m"), vector("c", "m"), vector("blank", "m", null), vector("old", "x"), vector("theirs", "m")),
        )
        val scope = LibraryScope("me", setOf("mine"))

        val read = buildList {
            var after: Long? = 0L
            while (after != null) {
                val page = vectors.descriptions(scope, "m", after, limit = 2)
                addAll(page.rows)
                after = page.next
            }
        }

        assertEquals(listOf("a", "b", "c"), read.map { it.postId.sourcePostId })
        assertArrayEquals(EMBEDDING, read.first().embedding)
        assertEquals(2, vectors.undescribed(scope, "m"))
    }

    @Test fun `a batch naming a post deleted before it was written stores the rest`() = runTest {
        library.ensureCodex("mine", "Mine")
        library.addItems("mine", listOf("kept", "gone").map(::post))
        library.removeItems("mine", setOf(id("gone")))
        database.openHelper.writableDatabase.execSQL("DELETE FROM posts WHERE source_post_id = 'gone'")

        vectors.putDescriptions(listOf(vector("kept", "m"), vector("gone", "m")))

        assertEquals(listOf("kept"), vectors.descriptions(LibraryScope("me", setOf("mine")), "m", 0, 10).rows.map { it.postId.sourcePostId })
    }

    @Test fun `progress counts searchable and unanalysable Library posts, and clearing keeps only the named model`() = runTest {
        library.ensureCodex("mine", "Mine")
        library.addItems("mine", listOf("a", "blank", "old", "todo").map(::post))
        vectors.putDescriptions(listOf(vector("a", "m"), vector("blank", "m", null), vector("old", "x")))

        assertEquals(DescriptionProgress(searchable = 1, unanalysable = 1, total = 4), vectors.observeDescriptionProgress("m").first())

        vectors.clearDescriptions(keepModelId = "m")
        assertEquals(setOf("old", "todo"), vectors.libraryPostsWithoutDescription("m", 10).map { it.id.sourcePostId }.toSet())
        assertEquals(listOf("old", "todo", "a", "blank").sorted(), vectors.libraryPostsWithoutDescription("x", 10).map { it.id.sourcePostId }.sorted())

        vectors.clearDescriptions()
        assertEquals(DescriptionProgress(searchable = 0, unanalysable = 0, total = 4), vectors.observeDescriptionProgress("m").first())
    }

    private fun vector(post: String, model: String, embedding: ByteArray? = EMBEDDING) = DescriptionVector(id(post), model, embedding)

    private fun id(value: String) = PostId(SourceKey.PIXIV, value)

    private fun post(value: String) = Post(
        id = id(value), preview = ImageRef("https://cdn.test/$value.jpg", null, "image/jpeg"), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private companion object {
        val EMBEDDING = byteArrayOf(1, 2, 0, 0, -128, 63)
    }
}
