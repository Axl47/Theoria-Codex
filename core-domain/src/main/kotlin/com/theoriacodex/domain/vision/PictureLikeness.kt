package com.theoriacodex.domain.vision

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CopyKind { SamePicture, NearCopy }

data class LibraryMatch(val postId: PostId, val likeness: Float, val copies: List<PostId> = emptyList())

data class LibraryCopy(val postId: PostId, val kind: CopyKind, val likeness: Float?)

data class LibraryScope(val profileId: String, val codexIds: Set<String>)

sealed interface LikenessSearch {
    data class Found(val matches: List<LibraryMatch>) : LikenessSearch

    data object Failed : LikenessSearch
}

interface PictureLikeness {
    val ready: StateFlow<Boolean>

    val revision: StateFlow<Long>

    suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId> = emptySet()): LikenessSearch

    suspend fun copies(hash: Long?, embedding: ByteArray?, embeddingModelId: String?): List<LibraryCopy>

    suspend fun codexLikeness(embedding: ByteArray, modelId: String, codexIds: Set<String>, perCodex: Int): Map<String, List<Float>>

    suspend fun copyCandidates(profileId: String, targetCodexId: String, comparisonCodexIds: Set<String>): Map<String, Set<PostId>>

    suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>): Map<String, List<Float>>

    object None : PictureLikeness {
        override val ready: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

        override val revision: StateFlow<Long> = MutableStateFlow(0L).asStateFlow()

        override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>) = LikenessSearch.Failed

        override suspend fun copies(hash: Long?, embedding: ByteArray?, embeddingModelId: String?) = emptyList<LibraryCopy>()

        override suspend fun codexLikeness(embedding: ByteArray, modelId: String, codexIds: Set<String>, perCodex: Int) =
            emptyMap<String, List<Float>>()

        override suspend fun copyCandidates(profileId: String, targetCodexId: String, comparisonCodexIds: Set<String>) =
            emptyMap<String, Set<PostId>>()

        override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>) = emptyMap<String, List<Float>>()
    }
}

const val NEAR_COPY_LIKENESS = 0.95f

const val NEAR_COPY_MAX_DISTANCE = 16

const val SAVE_LIKENESS_PER_CODEX = 3

const val SAVE_LIKENESS_FLOOR = 0.80

const val SAVE_LIKENESS_SPAN = 0.15

fun saveVisualEvidence(best: List<Float>): Double =
    if (best.isEmpty()) 0.0 else ((best.average() - SAVE_LIKENESS_FLOOR) / SAVE_LIKENESS_SPAN).coerceIn(0.0, 1.0)
