package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.PictureVision
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.data.repository.VisionProgress
import com.theoriacodex.data.repository.VisualSignatureRepository
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

@OptIn(VisionCommit::class)
class PictureTaggerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @After
    fun tearDown() = scope.cancel()

    private open class RecordingSignatures : VisualSignatureRepository {
        val written = mutableListOf<PictureVision>()
        override fun observePictureHashes(): Flow<Map<PostId, Long>> = flowOf(emptyMap())
        override suspend fun putHashes(hashes: Map<PostId, Long?>) = Unit
        override suspend fun failPreviews(postIds: Collection<PostId>) = Unit
        override suspend fun libraryPostsWithoutSignature(limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun putVision(entries: List<PictureVision>) {
            written += entries
        }
        override suspend fun libraryPostsWithoutVision(modelId: String, limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun libraryPostsAwaitingFrames(modelId: String, limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun failFrames(postId: PostId, modelId: String, permanently: Boolean) = Unit
        override suspend fun unwantFrames(postIds: List<PostId>, modelId: String) = Unit
        override fun observeVisionChanges(): Flow<Unit> = flowOf(Unit)
        override suspend fun predictedTags(modelId: String): Map<PostId, List<PredictedTag>> =
            mapOf(PostId(SourceKey.DANBOORU, "stored") to listOf(PredictedTag("solo", 0.9f, PredictedTag.Kind.GENERAL)))
        override fun observeVisionProgress(modelId: String): Flow<VisionProgress> = flowOf(VisionProgress(0, 0, 0))
        override fun observeLibraryTotal(): Flow<Int> = flowOf(0)
        override suspend fun clearVision() = Unit
    }

    private object EmptySignatures : RecordingSignatures()

    @Test
    fun `while the model is absent the tagger answers Unavailable and knows nothing (ADR 0005, 0097)`() = runBlocking {
        val spec = VisualModelSpec.wdVitTaggerV3("https://models.test/")
        val store = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        val tagger = PictureTagger(
            store = store,
            signatures = EmptySignatures,
            pictures = object : PictureSource {
                override fun hasStill(post: Post): Boolean = error("the model is not ready, so no picture is inspected")
                override suspend fun still(post: Post) = error("the model is not ready, so no picture is loaded")
                override fun plays(post: Post): Boolean = false
                override suspend fun frames(post: Post): PostFrames = error("no frames are read for a still post")
            },
            scope = scope,
        )
        val post = Post(
            id = PostId(SourceKey.DANBOORU, "1"), preview = ImageRef("https://cdn.example/1.jpg", null, "image/jpeg"), full = null,
            pageUrl = null, width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null,
            createdAtEpochMs = null,
        )

        assertFalse(tagger.ready.value)
        assertEquals(PictureResult.Unavailable, tagger.analyze(post))
        assertNull(tagger.remembered(post.id))
        assertEquals(PictureLook.Blind, tagger.look(post))
        assertNull(tagger.known(post.id))
        assertEquals(PredictedTagIndex.Empty, tagger.library.value)
    }

    @Test
    fun `a batch committed after the model was deleted writes nothing (ADR 0097)`() = runBlocking {
        val spec = VisualModelSpec.wdVitTaggerV3("https://models.test/")
        val signatures = RecordingSignatures()
        val store = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        spec.files.forEach { file -> store.file(file).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(file.bytes.toInt())) }
        val installed = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        val tagger = PictureTagger(installed, signatures, StillOnly, scope)
        val result = mapOf(stillPost("1") to PictureResult.Analysed(emptyList(), ByteArray(8)))

        assertEquals(true, tagger.store(result))
        installed.delete()

        assertFalse(tagger.store(mapOf(stillPost("2") to PictureResult.Analysed(emptyList(), ByteArray(8)))))
        assertEquals(listOf(PostId(SourceKey.DANBOORU, "1")), signatures.written.map(PictureVision::postId))
    }

    private object StillOnly : PictureSource {
        override fun hasStill(post: Post): Boolean = true
        override suspend fun still(post: Post) = null
        override fun plays(post: Post): Boolean = false
        override suspend fun frames(post: Post): PostFrames = PostFrames.Unreadable
    }

    private fun stillPost(id: String) = Post(
        id = PostId(SourceKey.DANBOORU, id), preview = ImageRef("https://cdn.example/$id.jpg", null, "image/jpeg"), full = null,
        pageUrl = null, width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null,
        createdAtEpochMs = null,
    )
}
