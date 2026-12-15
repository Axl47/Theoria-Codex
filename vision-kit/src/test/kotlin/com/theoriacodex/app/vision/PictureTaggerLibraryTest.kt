package com.theoriacodex.app.vision

import android.graphics.Bitmap
import com.theoriacodex.data.repository.PictureVision
import com.theoriacodex.data.repository.PredictedTagCodec
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.data.repository.VisionProgress
import com.theoriacodex.data.repository.VisualSignatureRepository
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import java.security.MessageDigest
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(VisionCommit::class)
@RunWith(RobolectricTestRunner::class)
class PictureTaggerLibraryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)

    @After
    fun tearDown() = scope.cancel()

    private val model = ByteArray(1_000) { it.toByte() }
    private val words = "tag_id,name,category,count\n1,solo,0,10\n".toByteArray()
    private val spec = VisualModelSpec(
        "test-model-1", "test model", "https://models.test/",
        listOf(ModelFile(VisualModelSpec.WD_MODEL.name, model.size.toLong(), sha(model)), ModelFile(VisualModelSpec.WD_VOCABULARY.name, words.size.toLong(), sha(words))),
    )

    @Test
    fun `stored tags fill the index at start, then follow the tagger's own writes with no further read (ADR 0097)`() = runTest {
        val signatures = Signatures((0 until 10).map(::id) + id(STORED))
        signatures.seed(id(STORED), listOf(tag("solo", 0.9f)))
        val tagger = started(signatures)
        assertEquals(1, signatures.tagReads)

        repeat(10) { index ->
            tagger.store(mapOf(post(index) to PictureResult.Analysed(listOf(tag("sky", 0.4567f)), ByteArray(8))))
            advanceTimeBy(100)
        }
        assertEquals(signatures.fresh(spec.id) - (0 until 10).map(::id).toSet(), tagger.library.value.byPost)

        settle()
        assertEquals(signatures.fresh(spec.id), tagger.library.value.byPost)
        assertEquals(11, tagger.library.value.byPost.size)
        assertEquals(1, signatures.tagReads)
    }

    @Test
    fun `the tag index equals a fresh read after random still results, frame results, model deletes and rows removed outside the tagger (ADR 0097)`() = runTest {
        listOf(3, 17, 2_026).forEach { seed ->
            val random = Random(seed)
            val signatures = Signatures((0 until POSTS - 5).map(::id))
            signatures.seed(id(0), listOf(tag("solo", 0.9f)))
            val tagger = started(signatures)
            repeat(STEPS) { step ->
                when (random.nextInt(10)) {
                    in 0..3 -> tagger.store((0..random.nextInt(3)).associate { post(random.nextInt(POSTS)) to result(random) })
                    4, 5 -> tagger.storeFrames(id(random.nextInt(POSTS)), result(random))
                    6 -> tagger.forget()
                    7 -> signatures.remove(id(random.nextInt(POSTS)))
                    8 -> signatures.keep(id(random.nextInt(POSTS)))
                    else -> signatures.hash(id(random.nextInt(POSTS)))
                }
                settle()
                assertEquals("seed $seed step $step", signatures.fresh(spec.id), tagger.library.value.byPost)
            }
        }
    }

    @Test
    fun `a row removed outside the tagger is noticed by a count at the next settle and read again once (ADR 0097)`() = runTest {
        val signatures = Signatures(listOf(id(0), id(1)))
        signatures.seed(id(0), listOf(tag("solo", 0.9f)))
        signatures.seed(id(1), listOf(tag("sky", 0.6f)))
        val tagger = started(signatures)

        signatures.remove(id(0))
        settle()
        assertEquals(mapOf(id(1) to listOf(tag("sky", 0.6f))), tagger.library.value.byPost)
        assertEquals(2, signatures.tagReads)

        signatures.hash(id(1))
        settle()
        assertEquals(2, signatures.tagReads)
    }

    @Test
    fun `a cancelled frame commit invalidates the mirror so the next settle reads the committed tags (ADR 0097)`() = runTest {
        val signatures = Signatures(listOf(id(0)))
        signatures.seed(id(0), listOf(tag("solo", 0.9f)))
        val tagger = started(signatures)
        assertEquals(1, signatures.tagReads)

        signatures.cancelAfterNextWrite = true
        val cancelled = try {
            tagger.storeFrames(id(0), PictureResult.Analysed(listOf(tag("sky", 0.9f)), ByteArray(8)))
            false
        } catch (_: CancellationException) {
            true
        }
        assertTrue(cancelled)

        settle()
        assertEquals(mapOf(id(0) to listOf(tag("sky", 0.9f))), tagger.library.value.byPost)
        assertEquals(2, signatures.tagReads)
    }

    private suspend fun TestScope.started(signatures: Signatures): PictureTagger {
        val tagger = PictureTagger(readyStore(), signatures, Stills, backgroundScope)
        runCurrent()
        withContext(Dispatchers.Default) { withTimeout(5_000) { tagger.library.first { it.byPost == signatures.fresh(spec.id) && it.baseRates.isNotEmpty() } } }
        return tagger
    }

    private fun TestScope.settle() {
        advanceTimeBy(LIBRARY_SETTLE_MS + 1)
        runCurrent()
    }

    private fun result(random: Random): PictureResult = when (random.nextInt(4)) {
        0 -> PictureResult.Unanalysable
        1 -> PictureResult.Unreachable
        else -> PictureResult.Analysed(List(random.nextInt(3)) { tag("t${random.nextInt(5)}", 0.35f + random.nextFloat() * 0.65f) }, ByteArray(8))
    }

    private fun readyStore(): VisualModelStore {
        val folders = VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
        spec.files.zip(listOf(model, words)).forEach { (file, bytes) -> folders.file(file).apply { parentFile!!.mkdirs() }.writeBytes(bytes) }
        return VisualModelStore(spec, folder.root, OkHttpClient(), scope) { }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun tag(name: String, score: Float) = PredictedTag(name, score, PredictedTag.Kind.GENERAL)

    private fun id(index: Int) = PostId(SourceKey.DANBOORU, "p$index")

    private fun post(index: Int) = Post(
        id = id(index), preview = ImageRef("https://cdn.test/$index.jpg", null, "image/jpeg"), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private object Stills : PictureSource {
        override fun hasStill(post: Post): Boolean = true
        override suspend fun still(post: Post): Bitmap? = null
        override fun plays(post: Post): Boolean = false
        override suspend fun frames(post: Post): PostFrames = PostFrames.Unreadable
    }

    private class Signatures(rows: List<PostId>) : VisualSignatureRepository {
        private val rows = rows.toMutableSet()
        private val stored = HashMap<PostId, Pair<String, String?>>()
        private val changes = MutableStateFlow(0)
        var tagReads = 0
        var cancelAfterNextWrite = false

        fun fresh(modelId: String): Map<PostId, List<PredictedTag>> =
            stored.mapNotNull { (id, row) -> row.second?.takeIf { row.first == modelId }?.let { id to PredictedTagCodec.decode(it) } }.toMap()

        fun seed(id: PostId, tags: List<PredictedTag>) {
            stored[id] = "test-model-1" to PredictedTagCodec.encode(tags)
        }

        fun remove(id: PostId) {
            rows -= id
            if (stored.remove(id) != null) changes.value++
        }

        fun keep(id: PostId) {
            rows += id
        }

        fun hash(id: PostId) {
            if (id in rows) changes.value++
        }

        override suspend fun putVision(entries: List<PictureVision>) {
            val written = entries.filter { it.postId in rows }
            written.forEach { stored[it.postId] = it.modelId to it.tags?.let(PredictedTagCodec::encode) }
            if (written.isNotEmpty()) changes.value++
            if (cancelAfterNextWrite) {
                cancelAfterNextWrite = false
                throw CancellationException("stopped after commit")
            }
        }

        override suspend fun clearVision() {
            stored.clear()
            changes.value++
        }

        override fun observeVisionChanges(): Flow<Unit> = changes.map { }
        override suspend fun predictedTags(modelId: String): Map<PostId, List<PredictedTag>> = fresh(modelId).also { tagReads++ }
        override suspend fun predictedTagCount(modelId: String): Int = fresh(modelId).size
        override fun observePictureHashes(): Flow<Map<PostId, Long>> = flowOf(emptyMap())
        override suspend fun putHashes(hashes: Map<PostId, Long?>) = Unit
        override suspend fun failPreviews(postIds: Collection<PostId>) = Unit
        override suspend fun libraryPostsWithoutSignature(limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun libraryPostsWithoutVision(modelId: String, limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun libraryPostsAwaitingFrames(modelId: String, limit: Int, skip: Int): List<Post> = emptyList()
        override suspend fun failFrames(postId: PostId, modelId: String, permanently: Boolean) = Unit
        override suspend fun unwantFrames(postIds: List<PostId>, modelId: String) = Unit
        override fun observeVisionProgress(modelId: String): Flow<VisionProgress> = flowOf(VisionProgress(0, 0, 0))
        override fun observeLibraryTotal(): Flow<Int> = flowOf(0)
    }

    private companion object {
        const val STORED = 99
        const val POSTS = 20
        const val STEPS = 300
    }
}
