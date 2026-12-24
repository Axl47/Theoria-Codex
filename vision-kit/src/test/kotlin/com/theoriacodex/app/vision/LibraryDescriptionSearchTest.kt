package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.DescriptionProgress
import com.theoriacodex.data.repository.DescriptionRow
import com.theoriacodex.data.repository.DescriptionVector
import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.data.repository.SignaturePage
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PhraseRank
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(VisionCommit::class)
class LibraryDescriptionSearchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val library = LibraryScope("profile", setOf("codex"))

    @After
    fun tearDown() = scope.cancel()

    private val bytes = ByteArray(16) { it.toByte() }
    private val spec = VisualModelSpec(
        "test-description-1", "test description model", "https://models.test/",
        listOf(VisualModelSpec.CLIP_MERGES, VisualModelSpec.CLIP_IMAGE, VisualModelSpec.CLIP_TEXT).map { ModelFile(it.name, bytes.size.toLong(), sha(bytes)) },
    )

    private fun sha(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }

    private fun store(installed: Boolean): VisualModelStore {
        if (installed) {
            val placing = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
            spec.files.forEach { placing.file(it).apply { parentFile!!.mkdirs() }.writeBytes(bytes) }
        }
        return VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
    }

    private fun id(n: Int) = PostId(SourceKey.DANBOORU, "p$n")

    private class Vectors(private val rows: List<DescriptionRow>, private val undescribed: Int) : DescriptionVectorRepository {
        val reads = ArrayList<Long>()

        override suspend fun descriptions(scope: LibraryScope, modelId: String, afterRowId: Long, limit: Int): SignaturePage<DescriptionRow> {
            reads += afterRowId
            val page = rows.filter { it.rowId > afterRowId }.take(limit)
            return SignaturePage(page, page.lastOrNull()?.rowId?.takeIf { page.size == limit })
        }

        override suspend fun undescribed(scope: LibraryScope, modelId: String): Int = undescribed
        override suspend fun putDescriptions(entries: List<DescriptionVector>) = error("search never writes")
        override suspend fun libraryPostsWithoutDescription(modelId: String, limit: Int, skip: Int): List<Post> = error("search never indexes")
        override fun observeDescriptionProgress(modelId: String): Flow<DescriptionProgress> = error("search never observes")
        override suspend fun clearDescriptions(keepModelId: String?) = error("search never clears")
    }

    private fun post(id: PostId) = Post(
        id = id, preview = ImageRef(null, null, null), full = null, pageUrl = null, width = null, height = null,
        canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private class Phrases(private val vector: FloatArray) : ClipTextModel {
        var opened = 0

        override fun embed(phrase: String): FloatArray = vector
        override fun close() = Unit
    }

    private fun row(n: Int, vararg values: Float) = DescriptionRow(n.toLong(), id(n), PictureEmbedding.encode(values))

    @Test
    fun `a phrase scores every stored picture across pages and counts the posts not searched yet`() = runBlocking {
        val vectors = Vectors(listOf(row(1, 1f, 0f), row(2, 0.6f, 0.8f), row(3, 0f, 1f), row(4, 0.8f, 0.6f)), undescribed = 7)
        val search = LibraryDescriptionSearch(store(installed = true), vectors, { PredictedTagIndex.Empty }, scope, pageSize = 2, openModel = { _, _ -> Phrases(floatArrayOf(1f, 0f)) })

        val ranked = search.rank("anything", library) as PhraseRank.Ranked

        assertEquals(listOf(id(1), id(4), id(2)), ranked.scores.entries.sortedByDescending { it.value }.map { it.key })
        assertEquals(50, ranked.shown)
        assertEquals(7, ranked.notSearched)
        assertEquals(listOf(0L, 2L, 4L), vectors.reads)
    }

    @Test
    fun `tags that cannot be read fail the search`() = runBlocking {
        val search = LibraryDescriptionSearch(
            store(installed = true), Vectors(emptyList(), undescribed = 0), { error("tags unreadable") }, scope,
            openModel = { _, _ -> Phrases(floatArrayOf(1f)) },
        )

        assertEquals(PhraseRank.Failed, search.rank("anything", library))
    }

    @Test
    fun `without the model nothing is opened or read`() = runBlocking {
        val vectors = Vectors(emptyList(), undescribed = 0)
        val phrases = Phrases(floatArrayOf(1f))
        val search = LibraryDescriptionSearch(store(installed = false), vectors, { PredictedTagIndex.Empty }, scope, openModel = { _, _ -> phrases.also { it.opened++ } })

        assertEquals(PhraseRank.Unavailable, search.rank("anything", library))
        assertEquals(0, phrases.opened)
        assertTrue(vectors.reads.isEmpty())
    }

    @Test
    fun `a post fits a phrase by its picture, and the phrase is read once`() = runBlocking {
        val phrases = Phrases(floatArrayOf(1f, 0f))
        val looks = mapOf(id(1) to floatArrayOf(0.8f, 0.6f), id(2) to floatArrayOf(0f, 1f))
        val search = LibraryDescriptionSearch(
            store(installed = true), Vectors(emptyList(), undescribed = 0), { PredictedTagIndex.Empty }, scope,
            look = { post -> looks[post.id]?.let { PictureResult.Analysed(emptyList(), PictureEmbedding.encode(it)) } ?: PictureResult.Unreachable },
            openModel = { _, _ -> phrases.also { it.opened++ } },
        )

        val fits = (1..3).map { search.fit("rain", post(id(it))) }

        assertEquals(0.8f, fits[0]!!, 0.01f)
        assertEquals(0f, fits[1]!!, 0.01f)
        assertEquals(null, fits[2])
        assertEquals(1, phrases.opened)
    }
}
