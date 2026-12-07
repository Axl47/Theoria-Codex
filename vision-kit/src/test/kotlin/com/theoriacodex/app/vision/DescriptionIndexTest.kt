package com.theoriacodex.app.vision

import android.graphics.Bitmap
import com.theoriacodex.data.repository.DescriptionProgress
import com.theoriacodex.data.repository.DescriptionRow
import com.theoriacodex.data.repository.DescriptionVector
import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.data.repository.SignaturePage
import com.theoriacodex.data.repository.PictureVision
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.data.repository.VisionProgress
import com.theoriacodex.data.repository.VisualSignatureRepository
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@OptIn(VisionCommit::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DescriptionIndexTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private class Vectors(private val library: List<Post>) : DescriptionVectorRepository {
        val stored = LinkedHashMap<PostId, ByteArray?>()

        override suspend fun putDescriptions(entries: List<DescriptionVector>) {
            entries.forEach { stored[it.postId] = it.embedding }
        }

        override suspend fun libraryPostsWithoutDescription(modelId: String, limit: Int, skip: Int): List<Post> =
            library.filter { it.id !in stored }.drop(skip).take(limit)

        override suspend fun descriptions(scope: LibraryScope, modelId: String, afterRowId: Long, limit: Int): SignaturePage<DescriptionRow> =
            error("not read while indexing")

        override suspend fun undescribed(scope: LibraryScope, modelId: String): Int = error("not read while indexing")

        override fun observeDescriptionProgress(modelId: String): Flow<DescriptionProgress> = flowOf(DescriptionProgress(0, 0, 0))

        override suspend fun clearDescriptions(keepModelId: String?) = stored.clear()
    }

    private class Pictures(private val still: suspend (Post) -> Bitmap?, private val hasStill: (Post) -> Boolean = { true }) : PictureSource {
        override fun hasStill(post: Post): Boolean = hasStill.invoke(post)
        override suspend fun still(post: Post): Bitmap? = still.invoke(post)
        override fun plays(post: Post): Boolean = false
        override suspend fun frames(post: Post): PostFrames = error("stills only")
    }

    private class Embedder(private val onEmbed: () -> Unit = {}) : ClipImageModel {
        override fun embed(picture: Bitmap): FloatArray {
            onEmbed()
            return floatArrayOf(picture.width.toFloat(), 1f)
        }

        override fun close() = Unit
    }

    private val bytes = ByteArray(16) { it.toByte() }
    private val spec = VisualModelSpec(
        "test-description-1", "test description model", "https://models.test/",
        listOf(VisualModelSpec.CLIP_MERGES, VisualModelSpec.CLIP_IMAGE, VisualModelSpec.CLIP_TEXT).map { ModelFile(it.name, bytes.size.toLong(), sha(bytes)) },
    )

    private fun sha(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }

    private fun readyStore(onDeleted: suspend () -> Unit = {}): VisualModelStore {
        val placing = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        spec.files.forEach { placing.file(it).apply { parentFile!!.mkdirs() }.writeBytes(bytes) }
        return VisualModelStore(spec, folder.root, OkHttpClient(), scope, onDeleted)
    }

    private fun post(id: String) = Post(
        id = PostId(SourceKey.DANBOORU, id), preview = ImageRef("https://cdn.test/$id.jpg", null, "image/jpeg"),
        full = null, pageUrl = null, width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(),
        authorName = null, createdAtEpochMs = null,
    )

    private fun picture(side: Int) = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)

    @Test
    fun `an unreachable preview first in the Library does not stop the pass, and is left for the next run`() = runBlocking {
        val posts = listOf(post("dead")) + List(12) { post("p$it") } + post("blank")
        val vectors = Vectors(posts)
        val index = DescriptionIndex(
            readyStore(), vectors, Pictures(still = { if (it.id.sourcePostId == "dead") null else picture(4) }, hasStill = { it.id.sourcePostId != "blank" }),
            scope, openModel = { Embedder() },
        )

        assertFalse(LibraryVisionBackfill(dummyTagger(), NoSignatures, hot = { false }).drain(index))

        assertEquals((posts - post("dead")).map(Post::id).toSet(), vectors.stored.keys)
        assertNull(vectors.stored.getValue(post("blank").id))
        assertEquals(listOf("dead"), vectors.libraryPostsWithoutDescription("m", 10, 0).map { it.id.sourcePostId })
    }

    @Test
    fun `a batch finishing after the model was deleted writes nothing, and the rows are gone (ADR 0261)`() = runBlocking {
        val posts = List(3) { post("p$it") }
        val vectors = Vectors(posts)
        vectors.putDescriptions(listOf(DescriptionVector(post("old").id, spec.id, bytes)))
        val embedding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        lateinit var index: DescriptionIndex
        val store = readyStore { index.forget() }
        index = DescriptionIndex(store, vectors, Pictures(still = { picture(4) }), scope, openModel = {
            Embedder { embedding.complete(Unit); runBlocking { release.await() } }
        })

        val pass = scope.async { LibraryVisionBackfill(dummyTagger(), NoSignatures, hot = { false }).drain(index) }
        embedding.await()
        val deleting = scope.async { store.delete() }
        release.complete(Unit)
        deleting.await()

        assertFalse(pass.await())
        assertEquals(emptyMap<PostId, ByteArray?>(), vectors.stored)
        assertEquals(ModelState.Absent, store.states.value)
    }

    private object NoSignatures : VisualSignatureRepository {
        override fun observePictureHashes(): Flow<Map<PostId, Long>> = flowOf(emptyMap())
        override suspend fun putHashes(hashes: Map<PostId, Long?>) = Unit
        override suspend fun failPreviews(postIds: Collection<PostId>) = error("the description pass never stamps previews")
        override suspend fun libraryPostsWithoutSignature(limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun putVision(entries: List<PictureVision>) = Unit
        override suspend fun libraryPostsWithoutVision(modelId: String, limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun libraryPostsAwaitingFrames(modelId: String, limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun failFrames(postId: PostId, modelId: String, permanently: Boolean) = Unit
        override suspend fun unwantFrames(postIds: List<PostId>, modelId: String) = Unit
        override fun observeVisionChanges(): Flow<Unit> = flowOf(Unit)
        override suspend fun predictedTags(modelId: String): Map<PostId, List<PredictedTag>> = emptyMap()
        override fun observeVisionProgress(modelId: String): Flow<VisionProgress> = flowOf(VisionProgress(0, 0, 0))
        override fun observeLibraryTotal(): Flow<Int> = flowOf(0)
        override suspend fun clearVision() = Unit
    }

    private fun dummyTagger(): PictureTagger =
        PictureTagger(VisualModelStore(VisualModelSpec.wdVitTaggerV3("https://models.test/"), folder.newFolder(), OkHttpClient(), scope) { }, NoSignatures, Pictures({ null }), scope)
}
