package com.theoriacodex.app.vision

import android.graphics.Bitmap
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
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
        var cleared = 0
        override suspend fun clearVision() {
            cleared++
        }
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
        val tagger = PictureTagger(installed, signatures, Stills(), scope)
        val result = mapOf(stillPost("1") to PictureResult.Analysed(emptyList(), ByteArray(8)))

        assertEquals(true, tagger.store(result))
        installed.delete()

        assertFalse(tagger.store(mapOf(stillPost("2") to PictureResult.Analysed(emptyList(), ByteArray(8)))))
        assertEquals(listOf(PostId(SourceKey.DANBOORU, "1")), signatures.written.map(PictureVision::postId))
    }

    @Test
    fun `installed files that no longer match their pins are removed with the model's rows instead of retried (ADR 0261)`() = runBlocking {
        val spec = VisualModelSpec.wdVitTaggerV3("https://models.test/")
        val signatures = RecordingSignatures()
        val placing = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        spec.files.forEach { file -> placing.file(file).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(file.bytes.toInt())) }
        val damaged = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { signatures.clearVision() }
        val tagger = PictureTagger(damaged, signatures, Stills(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)), scope)

        assertEquals(PictureResult.Unavailable, tagger.analyzeStill(stillPost("1")))

        assertEquals(ModelState.Failed(ModelFailure.MISMATCH), damaged.states.value)
        assertEquals(1, signatures.cleared)
        assertFalse(tagger.ready.value)
        assertFalse(damaged.files.any(java.io.File::exists))
    }

    @Test
    fun `a removal ended by process death keeps model and rows before the rename, and start-up removes both after it (ADR 0261)`() = runBlocking {
        val spec = VisualModelSpec.wdVitTaggerV3("https://models.test/")
        val signatures = RecordingSignatures()
        val placing = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        spec.files.forEach { file -> placing.file(file).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(file.bytes.toInt())) }
        val directory = placing.files.first().parentFile!!
        val beforeRename = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        PictureTagger(beforeRename, signatures, Stills(), scope).reconcile()
        assertEquals(listOf(ModelState.Ready, 0), listOf(beforeRename.states.value, signatures.cleared))

        val discarded = java.io.File(directory.parentFile, "${directory.name}.removed")
        check(directory.renameTo(discarded))
        val afterRename = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        PictureTagger(afterRename, signatures, Stills(), scope).reconcile()

        assertEquals(listOf(ModelState.Absent, 1), listOf(afterRename.states.value, signatures.cleared))
        withTimeout(5_000) { while (discarded.exists()) delay(10) }
    }

    @Test
    fun `start-up cleanup waits for a removal under way instead of reading readiness inside it (ADR 0261)`() = runBlocking {
        val spec = VisualModelSpec.wdVitTaggerV3("https://models.test/")
        val signatures = RecordingSignatures()
        val placing = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        spec.files.forEach { file -> placing.file(file).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(file.bytes.toInt())) }
        val removing = CompletableDeferred<Unit>()
        val store = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { removing.await() }
        val tagger = PictureTagger(store, signatures, Stills(), scope)
        val deleting = launch(Dispatchers.Default) { store.delete() }
        withTimeout(5_000) { while (tagger.ready.value) delay(5) }

        val reconciling = launch(Dispatchers.Default) { tagger.reconcile() }
        delay(100)
        assertEquals(0, signatures.cleared)
        removing.complete(Unit)
        joinAll(deleting, reconciling)

        assertEquals(1, signatures.cleared)
    }

    @Test
    fun `releasing the model stops a look whose caller left, so it never loads the model again (ADR 0135)`() = runBlocking {
        val words = "tag_id,name,category,count\n1,solo,0,10\n".toByteArray()
        val spec = VisualModelSpec("orphan-test-1", "orphan test", "https://models.test/", listOf(
            ModelFile(VisualModelSpec.WD_MODEL.name, 1, "unchecked"),
            ModelFile(VisualModelSpec.WD_VOCABULARY.name, words.size.toLong(), "unchecked"),
        ))
        val placing = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        placing.file(VisualModelSpec.WD_MODEL).apply { parentFile!!.mkdirs() }.writeBytes(byteArrayOf(0))
        placing.file(VisualModelSpec.WD_VOCABULARY).writeBytes(words)
        val opened = AtomicInteger()
        val reading = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val picture = CompletableDeferred<Bitmap>()
        val gated = object : PictureSource by Stills() {
            override suspend fun still(post: Post): Bitmap {
                reading.complete(Unit)
                var read = false
                try {
                    return picture.await().also { read = true }
                } finally {
                    if (!read) stopped.complete(Unit)
                }
            }
        }
        val store = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        val tagger = PictureTagger(store, EmptySignatures, gated, scope, openModel = { _, _ ->
            opened.incrementAndGet()
            object : PictureModel {
                override fun analyze(picture: Bitmap) = PictureAnalysis(floatArrayOf(1f), floatArrayOf(1f))
                override fun close() = Unit
            }
        })
        val caller = launch(Dispatchers.Default) { tagger.analyze(stillPost("left")) }
        reading.await()
        caller.cancelAndJoin()

        tagger.release()
        withTimeout(5_000) { stopped.await() }
        picture.complete(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))

        assertEquals(0, opened.get())
        assertNull(tagger.remembered(stillPost("left").id))
    }

    private class Stills(private val picture: Bitmap? = null) : PictureSource {
        override fun hasStill(post: Post): Boolean = true
        override suspend fun still(post: Post) = picture
        override fun plays(post: Post): Boolean = false
        override suspend fun frames(post: Post): PostFrames = PostFrames.Unreadable
    }

    private fun stillPost(id: String) = Post(
        id = PostId(SourceKey.DANBOORU, id), preview = ImageRef("https://cdn.example/$id.jpg", null, "image/jpeg"), full = null,
        pageUrl = null, width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null,
        createdAtEpochMs = null,
    )
}
