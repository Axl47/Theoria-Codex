package com.theoriacodex.app.vision

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

import com.theoriacodex.data.repository.CodexSignatureRow
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.data.repository.LibrarySignatures
import com.theoriacodex.data.repository.SignaturePage
import com.theoriacodex.data.repository.SignatureRow
import com.theoriacodex.data.repository.StoredSignature
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.CopyKind
import com.theoriacodex.domain.vision.LikenessSearch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryLikenessTest {
    private val signatures = FakeLibrarySignatures()
    private val ready = MutableStateFlow(true)
    private var model = "m"
    private val remembered = HashMap<PostId, PictureResult>()
    private val analysed = ArrayList<PostId>()
    private var analysis: PictureResult = PictureResult.Unreachable

    @Test fun `similar ranks the Library by likeness and shows each picture once with its copies in rank order, never the seed, its copies or excluded posts (ADR 0245)`() =
        runTest {
            signatures.stored[id("seed")] = StoredSignature(hash = 0L, analysed = true, embedding = vector(1f, 0f, 0f))
            signatures.library("seed", 0L, vector(1f, 0f, 0f))
            signatures.library("copy-of-seed", 1L, vector(0.99f, 0.01f, 0f))
            signatures.library("excluded", 999L, vector(1f, 0f, 0f))
            signatures.library("a", 0xFF00L, vector(0.9f, 0.1f, 0f))
            signatures.library("same-picture-as-a", 0xFF01L, vector(0.95f, 0.05f, 0f))
            signatures.library("far", null, vector(0f, 1f, 0f))
            signatures.library("hash-only", 0x123L, null)
            signatures.library("late-copy-of-a", 0xFF03L, vector(-0.6f, 0.8f, 0f))
            signatures.library("late-copy-of-seed", 3L, vector(-0.8f, 0.6f, 0f))

            remembered[id("unsaved")] = PictureResult.Analysed(emptyList(), vector(1f, 0f, 0f))
            val engine = engine(pageSize = 2)
            suspend fun similar(post: Post, limit: Int) =
                (engine.similar(post, LIBRARY, limit, analyse = false, exclude = setOf(id("excluded"))) as LikenessSearch.Found).matches
                    .map { it.postId.sourcePostId to it.copies.map(PostId::sourcePostId) }

            assertEquals(listOf("same-picture-as-a" to listOf("a", "late-copy-of-a"), "far" to emptyList<String>()), similar(post("seed"), limit = 10))
            assertEquals(listOf("same-picture-as-a" to listOf("a", "late-copy-of-a")), similar(post("seed"), limit = 1))
            assertEquals(
                listOf("seed" to listOf("copy-of-seed", "late-copy-of-seed"), "far" to emptyList<String>()),
                similar(post("unsaved").copy(pictureHash = 0xFF00L), limit = 10),
            )
        }

    @Test fun `the seed comes from storage, then this session, then an analysis only when allowed (ADR 0245)`() = runTest {
        signatures.library("other", null, vector(1f, 0f))
        signatures.stored[id("unreadable")] = StoredSignature(hash = null, analysed = true, embedding = null)
        remembered[id("seen")] = PictureResult.Analysed(emptyList(), vector(1f, 0f))
        val engine = engine()

        assertEquals(LikenessSearch.Found(emptyList()), engine.similar(post("unreadable"), LIBRARY, 5, analyse = true))
        assertEquals(listOf("other"), (engine.similar(post("seen"), LIBRARY, 5, analyse = true) as LikenessSearch.Found).matches.map { it.postId.sourcePostId })
        assertEquals(LikenessSearch.Found(emptyList()), engine.similar(post("new"), LIBRARY, 5, analyse = false))
        assertTrue(analysed.isEmpty())

        assertEquals(LikenessSearch.Failed, engine.similar(post("new"), LIBRARY, 5, analyse = true))
        analysis = PictureResult.Unanalysable
        assertEquals(LikenessSearch.Found(emptyList()), engine.similar(post("new"), LIBRARY, 5, analyse = true))
        analysis = PictureResult.Analysed(emptyList(), vector(1f, 0f))
        assertEquals(1, (engine.similar(post("new"), LIBRARY, 5, analyse = true) as LikenessSearch.Found).matches.size)
        assertEquals(3, analysed.size)
    }

    @Test fun `similar fails without a ready model or when the model changes during the scan (ADR 0245)`() = runTest {
        signatures.stored[id("seed")] = StoredSignature(null, true, vector(1f, 0f))
        signatures.library("other", null, vector(1f, 0f))
        ready.value = false
        assertEquals(LikenessSearch.Failed, engine().similar(post("seed"), LIBRARY, 5, analyse = true))

        ready.value = true
        signatures.onRead = { model = "replaced" }
        assertEquals(LikenessSearch.Failed, engine().similar(post("seed"), LIBRARY, 5, analyse = true))
    }

    @Test fun `similar reads the Library of the scope it was asked with, even when the active profile changes during the scan (ADR 0245)`() = runTest {
        signatures.stored[id("seed")] = StoredSignature(null, true, vector(1f, 0f))
        repeat(3) { signatures.library("p$it", null, vector(1f, it.toFloat())) }
        var active = LIBRARY
        signatures.onRead = { active = LibraryScope("profile-other", setOf("theirs")) }
        val engine = LibraryLikeness(signatures, ready, MutableStateFlow(0L), { model }, { null }, { analysis }, { active }, kotlinx.coroutines.Dispatchers.Unconfined, pageSize = 1)

        engine.similar(post("seed"), LIBRARY, limit = 10, analyse = false)

        assertEquals(4, signatures.scopes.size)
        assertTrue(signatures.scopes.all { it == LIBRARY })
    }

    @Test fun `copies lists the same picture by hash distance, then near copies by likeness, and only trusts an embedding of the current model (ADR 0245)`() =
        runTest {
            signatures.library("same-3", 0b111L, vector(0f, 1f))
            signatures.library("same-0", 0L, null)
            signatures.library("near-close-hash", 0x3FFL, vector(0.97f, 0.243f))
            signatures.library("near-no-hash", null, vector(0.99f, 0.14f))
            signatures.library("look-alike-far-hash", 0xFFFFFL, vector(1f, 0f))
            signatures.library("unrelated", 0xFFFFFFFFL, vector(0f, 1f))
            val engine = engine()

            val copies = engine.copies(0L, vector(1f, 0f), "m")
            assertEquals(
                listOf("same-0" to CopyKind.SamePicture, "same-3" to CopyKind.SamePicture, "near-no-hash" to CopyKind.NearCopy, "near-close-hash" to CopyKind.NearCopy),
                copies.map { it.postId.sourcePostId to it.kind },
            )
            assertEquals(null, copies.first().likeness)

            assertEquals(listOf("same-0", "same-3"), engine.copies(0L, vector(1f, 0f), "older").map { it.postId.sourcePostId })
            assertEquals(
                listOf("look-alike-far-hash", "near-no-hash", "near-close-hash"),
                engine.copies(null, vector(1f, 0f), "m").map { it.postId.sourcePostId },
            )
            assertTrue(engine.copies(null, vector(1f, 0f), "older").isEmpty())
            assertTrue(engine.copies(null, null, null).isEmpty())
            signatures.onRead = { ready.value = false }
            assertEquals(listOf("same-0" to null, "same-3" to null), engine.copies(0L, vector(1f, 0f), "m").map { it.postId.sourcePostId to it.likeness })
        }

    @Test fun `save likeness keeps each Codex's best few and credits every Codex holding a picture (ADR 0245)`() = runTest {
        signatures.stored[id("seed")] = StoredSignature(null, true, vector(1f, 0f))
        signatures.codex("a", "shared", null, vector(1f, 0f))
        signatures.codex("b", "shared", null, vector(1f, 0f))
        signatures.codex("a", "x", null, vector(0f, 1f))
        signatures.codex("a", "y", null, vector(0.6f, 0.8f))
        signatures.codex("a", "z", null, vector(0.8f, 0.6f))
        signatures.codex("a", "no-vector", 5L, null)
        signatures.codex("c", "elsewhere", null, vector(1f, 0f))

        val scores = engine().saveLikeness(listOf(post("seed")), analyse = false, setOf("a", "b"))

        assertEquals(setOf("a", "b"), scores.keys)
        assertEquals(3, scores.getValue("a").size)
        assertEquals(1f, scores.getValue("a")[0], 0.01f)
        assertEquals(0.8f, scores.getValue("a")[1], 0.01f)
        assertEquals(0.6f, scores.getValue("a")[2], 0.01f)
        assertEquals(1, scores.getValue("b").size)
        signatures.onRead = { model = "newer" }
        assertTrue(engine().saveLikeness(listOf(post("seed")), analyse = false, setOf("a")).isEmpty())
    }

    @Test fun `cleaning candidates are target posts with the same picture or a hash-close look-alike in each comparison, never just the identical post (ADR 0245)`() =
        runTest {
            val groups = mapOf(
                "identical" to hash("97b750923ceb3ffd"), "same" to hash("216363698b529b4a"), "look-alike" to hash("ea7b5bf55eb561a4"),
                "weak" to hash("795b929e9a9a80fd"), "far" to hash("94b2b8fda02f34a6"),
            )
            groups.forEach { (name, hash) -> signatures.codex("target", name, hash, vector(1f, 0f)) }
            signatures.codex("target", "unhashed", null, vector(1f, 0f))
            signatures.codex("other", "identical", groups.getValue("identical"), vector(1f, 0f))
            signatures.codex("other", "copy-of-same", groups.getValue("same") xor 0b11L, vector(0f, 1f))
            signatures.codex("other", "copy-of-look-alike", groups.getValue("look-alike") xor 0x3FFL, vector(0.97f, 0.243f))
            signatures.codex("other", "copy-of-weak", groups.getValue("weak") xor 0x3FL, vector(0.8f, 0.6f))
            signatures.codex("other", "copy-of-far", groups.getValue("far") xor 0x1FFFFL, vector(1f, 0f))
            signatures.codex("other", "copy-of-unhashed", null, vector(1f, 0f))
            repeat(32) { signatures.codex("other", "unread-$it", groups.getValue("look-alike") xor 0x1FL, null) }
            repeat(32) { signatures.codex("crowd", "unlike-$it", groups.getValue("look-alike") xor 0x1FL, vector(0f, 1f)) }
            suspend fun found(vararg comparisons: String) =
                engine().copyCandidates(MAIN, "target", comparisons.toSet()).mapValues { (_, posts) -> posts.map { it.sourcePostId }.toSet() }

            assertEquals(mapOf("other" to setOf("same", "look-alike"), "crowd" to emptySet()), found("other", "crowd"))
            signatures.onRead = { ready.value = false }
            assertEquals(mapOf("other" to setOf("same")), found("other"))
            signatures.onRead = {}
            assertEquals(mapOf("other" to setOf("same")), found("other"))
            assertThrows(IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking { engine().copyCandidates(MAIN, "target", setOf("profile_codex_someone_1")) }
            }
        }

    @Test fun `translations of one gallery that share a cover are never offered as copies of each other or of a cover repost (ADR 0006, 0245)`() =
        runTest {
            val cover = hash("97b750923ceb3ffd")
            signatures.codex("target", "english", cover, vector(1f, 0f))
            signatures.codex("target", "repost", cover xor 0b1L, vector(1f, 0f))
            signatures.codex("other", "chinese", cover xor 0b10L, vector(1f, 0f))
            signatures.codex("other", "korean", cover xor 0x3FFL, vector(1f, 0f))
            signatures.codex("other", "repost-copy", cover xor 0b11L, vector(1f, 0f))
            signatures.galleries += listOf("english", "chinese", "korean").map(::id)

            assertEquals(setOf(id("repost")), engine().copyCandidates(MAIN, "target", setOf("other")).getValue("other"))
            signatures.galleries += id("repost-copy")
            assertEquals(emptySet<PostId>(), engine().copyCandidates(MAIN, "target", setOf("other")).getValue("other"))
        }

    @Test fun `similar shows each translation of a gallery on its own, and a gallery seed hides none of them (ADR 0006, 0245)`() =
        runTest {
            signatures.stored[id("english")] = StoredSignature(hash = 0L, analysed = true, embedding = vector(1f, 0f, 0f))
            signatures.library("chinese", 1L, vector(0.99f, 0.01f, 0f))
            signatures.library("korean", 2L, vector(0.98f, 0.02f, 0f))
            signatures.library("repost", 3L, vector(0.985f, 0.015f, 0f))
            signatures.library("repost-copy", 7L, vector(0.96f, 0.04f, 0f))
            signatures.stored[id("single")] = StoredSignature(hash = 0L, analysed = true, embedding = vector(1f, 0f, 0f))
            signatures.galleries += listOf("english", "chinese", "korean").map(::id)
            suspend fun similar(seed: String) = (engine().similar(post(seed), LIBRARY, 10, analyse = false, exclude = emptySet()) as LikenessSearch.Found)
                .matches.map { it.postId.sourcePostId to it.copies.map(PostId::sourcePostId) }

            val byStorage = listOf("chinese" to emptyList(), "repost" to listOf("repost-copy"), "korean" to emptyList())
            assertEquals(byStorage, similar("english"))
            assertEquals(listOf("chinese" to emptyList<String>(), "korean" to emptyList()), similar("single"))
            signatures.stored[id("listed")] = StoredSignature(hash = 0L, analysed = true, embedding = vector(1f, 0f, 0f))
            val listedGallery = post("listed").copy(mediaCount = 2)
            assertEquals(byStorage, (engine().similar(listedGallery, LIBRARY, 10, analyse = false, exclude = emptySet()) as LikenessSearch.Found)
                .matches.map { it.postId.sourcePostId to it.copies.map(PostId::sourcePostId) })
        }

    @Test fun `save likeness reads one post's own picture, analysing only when allowed, and several posts by the mean of what is known (ADR 0245)`() =
        runTest {
            signatures.codex("a", "x", null, vector(1f, 0f))
            signatures.codex("b", "y", null, vector(0f, 1f))
            signatures.stored[id("stored")] = StoredSignature(null, true, vector(1f, 0f))
            remembered[id("seen")] = PictureResult.Analysed(emptyList(), vector(0f, 1f))
            val engine = engine()

            assertEquals(1f, engine.saveLikeness(listOf(post("stored")), analyse = false, setOf("a", "b")).getValue("a").single(), 0.01f)
            assertTrue(engine.saveLikeness(listOf(post("new")), analyse = false, setOf("a", "b")).isEmpty())
            assertTrue(analysed.isEmpty())
            analysis = PictureResult.Analysed(emptyList(), vector(0f, 1f))
            assertEquals(1f, engine.saveLikeness(listOf(post("new")), analyse = true, setOf("a", "b")).getValue("b").single(), 0.01f)
            val mean = engine.saveLikeness(listOf(post("stored"), post("seen"), post("unknown")), analyse = true, setOf("a", "b"))
            assertEquals(0.707f, mean.getValue("a").single(), 0.02f)
            assertEquals(0.707f, mean.getValue("b").single(), 0.02f)
            assertEquals(1, analysed.size)
            ready.value = false
            assertTrue(engine.saveLikeness(listOf(post("stored")), analyse = true, setOf("a")).isEmpty())
        }

    @Test fun `a scan cancelled between pages stops and the next call answers in full (ADR 0245)`() {
        val scope = TestScope(StandardTestDispatcher())
        signatures.stored[id("seed")] = StoredSignature(null, true, vector(1f, 0f))
        repeat(5) { signatures.library("p$it", null, vector(1f, it.toFloat())) }
        val gate = CompletableDeferred<Unit>()
        signatures.onRead = { if (signatures.reads == 2) gate.await() }
        val engine = engine(pageSize = 2, dispatcher = StandardTestDispatcher(scope.testScheduler))
        val first = scope.launch { engine.similar(post("seed"), LIBRARY, 10, analyse = false) }
        scope.advanceUntilIdle()
        first.cancel()
        scope.advanceUntilIdle()
        signatures.onRead = {}
        var answer: LikenessSearch? = null
        scope.launch { answer = engine.similar(post("seed"), LIBRARY, 10, analyse = false) }
        scope.advanceUntilIdle()

        assertTrue(first.isCancelled)
        assertEquals(5, (answer as LikenessSearch.Found).matches.size)
    }

    private fun engine(pageSize: Int = 1_000, dispatcher: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Unconfined) =
        LibraryLikeness(
            signatures, ready, MutableStateFlow(0L), { model }, { remembered[it] }, { post -> analysed += post.id; analysis },
            { LibraryScope(MAIN, emptySet()) }, dispatcher, pageSize,
        )

    private fun post(value: String) = Post(
        id = id(value), preview = ImageRef("https://cdn.example/$value.jpg", null, "image/jpeg"), full = null, pageUrl = null,
        width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    private companion object {
        const val MAIN = "profile-main"
        val LIBRARY = LibraryScope(MAIN, setOf("profile-main-codex"))
    }
}

internal fun id(value: String) = PostId(SourceKey.DANBOORU, value)

internal fun hash(hex: String): Long = hex.toULong(16).toLong()

internal fun vector(vararg values: Float): ByteArray = PictureEmbedding.encode(values)

internal class FakeLibrarySignatures : LibrarySignatures {
    private val libraryRows = ArrayList<SignatureRow>()
    private val codexRows = ArrayList<CodexSignatureRow>()
    val stored = HashMap<PostId, StoredSignature>()
    val scopes = ArrayList<LibraryScope>()
    var reads = 0
    var onRead: suspend () -> Unit = {}

    override fun observeLibraryChanges(): Flow<Unit> = flowOf(Unit)

    fun library(name: String, hash: Long?, embedding: ByteArray?) {
        libraryRows += SignatureRow(libraryRows.size + 1L, id(name), hash, embedding)
    }

    fun codex(codexId: String, name: String, hash: Long?, embedding: ByteArray?) {
        codexRows += CodexSignatureRow(codexRows.size + 1L, codexId, id(name), hash, embedding)
    }

    override suspend fun librarySignatures(scope: LibraryScope, modelId: String?, afterRowId: Long, limit: Int): SignaturePage<SignatureRow> {
        scopes += scope
        reads++
        onRead()
        return page(libraryRows.filter { it.rowId > afterRowId }, limit, SignatureRow::rowId)
    }

    override suspend fun codexSignatures(codexIds: Set<String>, modelId: String?, afterRowId: Long, limit: Int): SignaturePage<CodexSignatureRow> {
        reads++
        onRead()
        return page(codexRows.filter { it.codexId in codexIds && it.rowId > afterRowId }, limit, CodexSignatureRow::rowId)
    }

    private fun <T> page(rows: List<T>, limit: Int, rowId: (T) -> Long) =
        rows.take(limit).let { taken -> SignaturePage(taken, taken.takeIf { it.size == limit }?.last()?.let(rowId)) }

    override suspend fun signature(postId: PostId, modelId: String): StoredSignature? = stored[postId]

    val galleries = HashSet<PostId>()

    override suspend fun isGallery(postId: PostId): Boolean = postId in galleries
}
