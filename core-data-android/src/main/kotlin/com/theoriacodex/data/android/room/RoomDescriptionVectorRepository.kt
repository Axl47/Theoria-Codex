package com.theoriacodex.data.android.room

import androidx.room.withTransaction
import com.theoriacodex.data.repository.DescriptionProgress
import com.theoriacodex.data.repository.DescriptionRow
import com.theoriacodex.data.repository.DescriptionVector
import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.data.repository.PREVIEW_RETRY_MS
import com.theoriacodex.data.repository.SignaturePage
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class RoomDescriptionVectorRepository(
    private val database: TheoriaRoomDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) : DescriptionVectorRepository {
    private val dao = database.descriptionVectorDao()

    @VisionCommit
    override suspend fun putDescriptions(entries: List<DescriptionVector>) {
        if (entries.isEmpty()) return
        val now = clock()
        withContext(Dispatchers.IO) {
            database.withTransaction {
                for (entry in entries) dao.put(entry.postId.source.id, entry.postId.sourcePostId, entry.modelId, entry.embedding, now)
            }
        }
    }

    override suspend fun libraryPostsWithoutDescription(modelId: String, limit: Int, skip: Int): List<Post> =
        withContext(Dispatchers.IO) { dao.libraryPostsWithoutDescription(modelId, limit, skip, clock() - PREVIEW_RETRY_MS).decoded() }

    override suspend fun descriptions(scope: LibraryScope, modelId: String, afterRowId: Long, limit: Int): SignaturePage<DescriptionRow> =
        withContext(Dispatchers.IO) {
            dao.descriptions(scope.profileId, scope.codexIds.toList(), modelId, afterRowId, limit).page(limit, { it.rowId }) { row ->
                SourceKey.parse(row.source)?.let { source -> DescriptionRow(row.rowId, PostId(source, row.sourcePostId), row.embedding) }
            }
        }

    override suspend fun undescribed(scope: LibraryScope, modelId: String): Int =
        withContext(Dispatchers.IO) { dao.undescribed(scope.profileId, scope.codexIds.toList(), modelId, clock() - PREVIEW_RETRY_MS) }

    override fun observeDescriptionProgress(modelId: String): Flow<DescriptionProgress> =
        dao.observeProgress(modelId).map { DescriptionProgress(it.searchable, it.unanalysable, it.total) }.distinctUntilChanged()

    @VisionCommit
    override suspend fun clearDescriptions(keepModelId: String?) {
        withContext(Dispatchers.IO) { dao.clear(keepModelId) }
    }
}
