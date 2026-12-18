package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.CodexSignatureRow
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.data.repository.LibrarySignatures
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.SignaturePage
import com.theoriacodex.data.repository.SignatureRow
import com.theoriacodex.data.repository.StoredSignature
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SAME_PICTURE_MAX_DISTANCE
import com.theoriacodex.domain.model.isSamePicture
import com.theoriacodex.domain.model.isGallery
import com.theoriacodex.domain.model.pictureDistance
import com.theoriacodex.domain.vision.CopyKind
import com.theoriacodex.domain.vision.LibraryCopy
import com.theoriacodex.domain.vision.LibraryMatch
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.NEAR_COPY_LIKENESS
import com.theoriacodex.domain.vision.NEAR_COPY_MAX_DISTANCE
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.SAVE_LIKENESS_PER_CODEX
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

class LibraryLikeness(
    private val signatures: LibrarySignatures,
    override val ready: StateFlow<Boolean>,
    override val revision: StateFlow<Long>,
    private val modelId: () -> String,
    private val remembered: (PostId) -> PictureResult?,
    private val analyze: suspend (Post) -> PictureResult,
    private val scope: suspend () -> LibraryScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val pageSize: Int = PAGE_SIZE,
) : PictureLikeness {
    override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>): LikenessSearch = withContext(dispatcher) {
        if (!ready.value || limit <= 0) return@withContext LikenessSearch.Failed
        val model = modelId()
        val stored = signatures.signature(post.id, model)
        when (val found = seed(post, stored, analyse)) {
            SeedLook.Failed -> LikenessSearch.Failed
            SeedLook.None -> LikenessSearch.Found(emptyList())
            is SeedLook.Found -> rankLibrary(found.vector, model, scope, exclude + post.id)
                ?.let { ranked ->
                    val seedHash = (stored?.hash ?: post.pictureHash)?.takeUnless { post.isGallery }
                    LikenessSearch.Found(distinctPictures(ranked, post.id, seedHash, limit, Galleries(signatures)))
                } ?: LikenessSearch.Failed
        }
    }

    override suspend fun copies(hash: Long?, embedding: ByteArray?, embeddingModelId: String?): List<LibraryCopy> = withContext(dispatcher) {
        val model = modelId()
        val seed = embedding?.takeIf { ready.value && embeddingModelId == model }?.let(PictureVector::of)
        if (hash == null && seed == null) return@withContext emptyList()
        val found = ArrayList<RankedCopy>()
        library(scope(), model.takeIf { seed != null }) { row -> copyOf(row, hash, seed)?.let(found::add) }
        val trusted = if (seed == null || isCurrent(model)) found else found.mapNotNull { it.withoutLikeness() }
        trusted.sortedWith(COPIES_FIRST).map { it.copy }
    }

    override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>): Map<String, List<Float>> =
        withContext(dispatcher) {
            if (!ready.value || posts.isEmpty() || codexIds.isEmpty()) return@withContext emptyMap()
            val model = modelId()
            val seed = posts.singleOrNull()?.let { post -> (seed(post, signatures.signature(post.id, model), analyse) as? SeedLook.Found)?.vector }
                ?: meanOfKnown(posts.takeIf { it.size > 1 }.orEmpty(), model)
            seed?.let { codexScores(it, model, codexIds, SAVE_LIKENESS_PER_CODEX) }.orEmpty()
        }

    override suspend fun copyCandidates(profileId: String, targetCodexId: String, comparisonCodexIds: Set<String>): Map<String, Set<PostId>> =
        withContext(dispatcher) {
            require((comparisonCodexIds + targetCodexId).all { ProfileLibraryIds.belongsTo(it, profileId) }) { "Codices outside the profile" }
            if (comparisonCodexIds.isEmpty()) return@withContext emptyMap()
            val model = modelId()
            val vectors = isCurrent(model)
            val (targets, comparisons) = hashedMembers(targetCodexId, comparisonCodexIds, model.takeIf { vectors })
            val galleries = Galleries(signatures)
            suspend fun found(useVectors: Boolean) =
                comparisonCodexIds.associateWith { copiesAmong(targets, comparisons[it].orEmpty(), useVectors, galleries) }
            val found = found(vectors)
            if (!vectors || isCurrent(model)) found else found(useVectors = false)
        }

    private suspend fun copiesAmong(targets: List<Candidate>, comparisons: List<Candidate>, useVectors: Boolean, galleries: Galleries): Set<PostId> {
        val found = LinkedHashSet<PostId>()
        targets.forEachIndexed { index, target ->
            if (index % CHECK_EVERY == 0) currentCoroutineContext().ensureActive()
            if (target.hasCopyAmong(comparisons, useVectors, galleries)) found += target.postId
        }
        return found
    }

    private fun isCurrent(model: String) = ready.value && modelId() == model

    private suspend fun codexScores(seed: PictureVector, model: String, codexIds: Set<String>, perCodex: Int): Map<String, List<Float>> {
        if (!isCurrent(model) || codexIds.isEmpty() || perCodex <= 0) return emptyMap()
        val best = HashMap<String, MutableList<Float>>()
        codices(codexIds, model) { row ->
            PictureVector.of(row.embedding)?.let(seed::likeness)?.let { best.getOrPut(row.codexId, ::ArrayList).keepBest(it, perCodex) }
        }
        return if (isCurrent(model)) best else emptyMap()
    }

    private suspend fun meanOfKnown(posts: List<Post>, model: String): PictureVector? {
        val known = posts.mapNotNull { post ->
            (signatures.signature(post.id, model)?.embedding ?: (remembered(post.id) as? PictureResult.Analysed)?.embedding)
                ?.takeIf { PictureVector.of(it) != null }?.let(PictureEmbedding::decode)
        }
        val usable = known.filter { it.size == known.firstOrNull()?.size }
        if (usable.isEmpty()) return null
        return PictureVector.of(PictureEmbedding.encode(combineEmbeddings(usable, List(usable.size) { 1 })))
    }

    private suspend fun rankLibrary(seed: PictureVector, model: String, scope: LibraryScope, skip: Set<PostId>): List<Scored>? {
        val scored = ArrayList<Scored>()
        library(scope, model) { row ->
            if (row.postId in skip) return@library
            PictureVector.of(row.embedding)?.let(seed::likeness)?.let { scored += Scored(row.postId, row.hash, it) }
        }
        return if (isCurrent(model)) scored.sortedWith(BEST_FIRST) else null
    }

    private suspend fun hashedMembers(
        targetCodexId: String,
        comparisonCodexIds: Set<String>,
        model: String?,
    ): Pair<List<Candidate>, Map<String, List<Candidate>>> {
        val known = HashMap<PostId, Candidate>()
        val members = HashMap<String, LinkedHashSet<Candidate>>()
        codices(comparisonCodexIds + targetCodexId, model) { row ->
            val hash = row.hash ?: return@codices
            members.getOrPut(row.codexId, ::LinkedHashSet) += known.getOrPut(row.postId) { Candidate(row.postId, hash, row.embedding) }
        }
        return members[targetCodexId].orEmpty().toList() to (members - targetCodexId).mapValues { it.value.toList() }
    }

    private suspend fun seed(post: Post, stored: StoredSignature?, analyse: Boolean): SeedLook {
        PictureVector.of(stored?.embedding)?.let { return SeedLook.Found(it) }
        if (stored?.analysed == true) return SeedLook.None
        when (val held = remembered(post.id)) {
            is PictureResult.Analysed -> return PictureVector.of(held.embedding)?.let(SeedLook::Found) ?: SeedLook.None
            PictureResult.Unanalysable -> return SeedLook.None
            else -> Unit
        }
        if (!analyse) return SeedLook.None
        return when (val result = analyze(post)) {
            is PictureResult.Analysed -> PictureVector.of(result.embedding)?.let(SeedLook::Found) ?: SeedLook.None
            PictureResult.Unanalysable -> SeedLook.None
            PictureResult.Unreachable, PictureResult.Unavailable -> SeedLook.Failed
        }
    }

    private suspend fun library(scope: LibraryScope, model: String?, each: (SignatureRow) -> Unit) =
        pages({ after -> signatures.librarySignatures(scope, model, after, pageSize) }, each)

    private suspend fun codices(codexIds: Set<String>, model: String?, each: (CodexSignatureRow) -> Unit) =
        pages({ after -> signatures.codexSignatures(codexIds, model, after, pageSize) }, each)

    private suspend fun <T> pages(read: suspend (Long) -> SignaturePage<T>, each: (T) -> Unit) {
        var after: Long? = 0L
        while (after != null) {
            val page = read(after)
            currentCoroutineContext().ensureActive()
            page.rows.forEach(each)
            after = page.next
        }
    }

    private suspend fun distinctPictures(ranked: List<Scored>, seed: PostId, seedHash: Long?, limit: Int, galleries: Galleries): List<LibraryMatch> {
        val kept = ArrayList<Kept>(limit)
        for (candidate in ranked) {
            val hash = candidate.hash
            if (hash != null && seedHash != null && isSamePicture(seedHash, hash) && !galleries.has(seed) && !galleries.has(candidate.postId)) continue
            val picture = hash?.let { kept.firstOrNull { it.isPictureOf(hash) && !galleries.has(it.match.postId) } }
                ?.takeUnless { galleries.has(candidate.postId) }
            when {
                picture != null -> picture.copies += candidate.postId
                kept.size < limit -> kept += Kept(candidate)
            }
        }
        return kept.map { LibraryMatch(it.match.postId, it.match.likeness, it.copies) }
    }

    private class Scored(val postId: PostId, val hash: Long?, val likeness: Float)

    private class Kept(val match: Scored) {
        val copies = ArrayList<PostId>()

        fun isPictureOf(hash: Long) = match.hash?.let { isSamePicture(it, hash) } == true
    }

    private class Candidate(val postId: PostId, val hash: Long, embedding: ByteArray?) {
        val vector: PictureVector? by lazy { PictureVector.of(embedding) }

        private suspend fun isPictureCopy(other: Candidate, galleries: Galleries) = !galleries.has(postId) && !galleries.has(other.postId)

        suspend fun hasCopyAmong(comparisons: List<Candidate>, useVectors: Boolean, galleries: Galleries): Boolean {
            val own = vector.takeIf { useVectors }
            val close = ArrayList<Pair<Int, Candidate>>()
            for (other in comparisons) {
                if (other.postId == postId) continue
                val distance = pictureDistance(hash, other.hash)
                if (distance <= SAME_PICTURE_MAX_DISTANCE) {
                    if (galleries.has(postId)) return false
                    if (!galleries.has(other.postId)) return true
                    continue
                }
                if (own != null && distance <= NEAR_COPY_MAX_DISTANCE && other.vector != null) close += distance to other
            }
            own ?: return false
            return close.sortedWith(compareBy<Pair<Int, Candidate>> { it.first }.thenBy { it.second.postId.key }).take(MAX_LIKENESS_CHECKS)
                .any { (distance, other) -> isNearCopy(other.vector?.let(own::likeness), distance) && isPictureCopy(other, galleries) }
        }
    }

    private class Galleries(private val signatures: LibrarySignatures) {
        private val known = HashMap<PostId, Boolean>()

        suspend fun has(postId: PostId): Boolean = known[postId] ?: signatures.isGallery(postId).also { known[postId] = it }
    }

    private sealed interface SeedLook {
        class Found(val vector: PictureVector) : SeedLook

        data object None : SeedLook

        data object Failed : SeedLook
    }

    private companion object {
        const val PAGE_SIZE = 1_000
        const val CHECK_EVERY = 256
        const val MAX_LIKENESS_CHECKS = 32
        val BEST_FIRST = compareByDescending<Scored> { it.likeness }.thenBy { it.postId.key }
        val COPIES_FIRST = compareBy<RankedCopy> { it.copy.kind }.thenBy { it.order }.thenByDescending { it.copy.likeness ?: -2f }
            .thenBy { it.copy.postId.key }
    }
}

private class RankedCopy(val order: Int, val copy: LibraryCopy) {
    fun withoutLikeness(): RankedCopy? = takeIf { copy.kind == CopyKind.SamePicture }?.let { RankedCopy(order, copy.copy(likeness = null)) }
}

private fun copyOf(row: SignatureRow, hash: Long?, seed: PictureVector?): RankedCopy? {
    val rowHash = row.hash
    val distance = if (hash != null && rowHash != null) pictureDistance(hash, rowHash) else null
    val likeness = seed?.let { PictureVector.of(row.embedding)?.let(it::likeness) }
    return when {
        distance != null && distance <= SAME_PICTURE_MAX_DISTANCE -> RankedCopy(distance, LibraryCopy(row.postId, CopyKind.SamePicture, likeness))
        isNearCopy(likeness, distance) -> RankedCopy(0, LibraryCopy(row.postId, CopyKind.NearCopy, likeness))
        else -> null
    }
}

private fun isNearCopy(likeness: Float?, distance: Int?) =
    likeness != null && likeness >= NEAR_COPY_LIKENESS && (distance == null || distance <= NEAR_COPY_MAX_DISTANCE)

private fun MutableList<Float>.keepBest(likeness: Float, count: Int) {
    val at = indexOfFirst { it < likeness }.let { if (it < 0) size else it }
    if (at >= count) return
    add(at, likeness)
    if (size > count) removeAt(lastIndex)
}

private val PostId.key: String get() = "${source.id}\u0000$sourcePostId"
