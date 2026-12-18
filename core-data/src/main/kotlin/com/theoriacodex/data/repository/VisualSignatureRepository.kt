package com.theoriacodex.data.repository

import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.PredictedTag
import kotlinx.coroutines.flow.Flow

@RequiresOptIn(
    message = "Writes vision results; the caller must hold the lock that orders writes against a model delete (docs/adr/0097-picture-tagger-session-and-commits.md)",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class VisionCommit

interface VisualSignatureRepository {
    fun observePictureHashes(): Flow<Map<PostId, Long>>

    suspend fun putHashes(hashes: Map<PostId, Long?>)

    suspend fun failPreviews(postIds: Collection<PostId>)

    suspend fun previewRetryWait(restingAtEpochMs: Long): Long? = null

    suspend fun libraryPostsWithoutSignature(limit: Int, skip: Int = 0): List<Post>

    @VisionCommit
    suspend fun putVision(entries: List<PictureVision>)

    suspend fun libraryPostsWithoutVision(modelId: String, limit: Int, skip: Int = 0): List<Post>

    suspend fun libraryPostsAwaitingFrames(modelId: String, limit: Int, skip: Int = 0): List<Post>

    @VisionCommit
    suspend fun failFrames(postId: PostId, modelId: String, permanently: Boolean)

    @VisionCommit
    suspend fun unwantFrames(postIds: List<PostId>, modelId: String)

    fun observeVisionChanges(): Flow<Unit>

    suspend fun predictedTags(modelId: String): Map<PostId, List<PredictedTag>>

    suspend fun predictedTagCount(modelId: String): Int = predictedTags(modelId).size

    fun observeVisionProgress(modelId: String): Flow<VisionProgress>

    fun observeLibraryTotal(): Flow<Int>

    @VisionCommit
    suspend fun clearVision()
}

interface LibrarySignatures {
    suspend fun librarySignatures(scope: LibraryScope, modelId: String?, afterRowId: Long, limit: Int): SignaturePage<SignatureRow>

    suspend fun codexSignatures(codexIds: Set<String>, modelId: String?, afterRowId: Long, limit: Int): SignaturePage<CodexSignatureRow>

    suspend fun signature(postId: PostId, modelId: String): StoredSignature?

    suspend fun isGallery(postId: PostId): Boolean

    fun observeLibraryChanges(): Flow<Unit>
}

class SignaturePage<T>(val rows: List<T>, val next: Long?)

class SignatureRow(val rowId: Long, val postId: PostId, val hash: Long?, val embedding: ByteArray?)

class CodexSignatureRow(val rowId: Long, val codexId: String, val postId: PostId, val hash: Long?, val embedding: ByteArray?)

class StoredSignature(val hash: Long?, val analysed: Boolean, val embedding: ByteArray?)

data class PictureVision(
    val postId: PostId,
    val modelId: String,
    val embedding: ByteArray?,
    val tags: List<PredictedTag>?,
    val frames: VisionFrames = VisionFrames.NONE,
) {
    override fun equals(other: Any?): Boolean = other is PictureVision && postId == other.postId && modelId == other.modelId &&
        tags == other.tags && frames == other.frames && (embedding contentEquals other.embedding)

    override fun hashCode(): Int =
        31 * (31 * (31 * (31 * postId.hashCode() + modelId.hashCode()) + (embedding?.contentHashCode() ?: 0)) + (tags?.hashCode() ?: 0)) +
            frames.hashCode()
}

enum class VisionFrames { NONE, WANTED, READ }

const val MAX_FRAME_ATTEMPTS = 3

const val PREVIEW_RETRY_MS = 24 * 60 * 60 * 1000L

data class VisionProgress(val tagged: Int, val awaitingFrames: Int, val total: Int) {
    val finished: Int get() = tagged - awaitingFrames
}
