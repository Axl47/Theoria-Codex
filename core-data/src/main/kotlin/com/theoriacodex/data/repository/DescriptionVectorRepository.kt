package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.LibraryScope
import kotlinx.coroutines.flow.Flow

class DescriptionVector(val postId: PostId, val modelId: String, val embedding: ByteArray?)

class DescriptionRow(val rowId: Long, val postId: PostId, val embedding: ByteArray)

data class DescriptionProgress(val searchable: Int, val unanalysable: Int, val total: Int)

interface DescriptionVectorRepository {
    @VisionCommit
    suspend fun putDescriptions(entries: List<DescriptionVector>)

    suspend fun libraryPostsWithoutDescription(modelId: String, limit: Int, skip: Int = 0): List<Post>

    suspend fun descriptions(scope: LibraryScope, modelId: String, afterRowId: Long, limit: Int): SignaturePage<DescriptionRow>

    suspend fun undescribed(scope: LibraryScope, modelId: String): Int

    fun observeDescriptionProgress(modelId: String): Flow<DescriptionProgress>

    @VisionCommit
    suspend fun clearDescriptions(keepModelId: String? = null)
}
