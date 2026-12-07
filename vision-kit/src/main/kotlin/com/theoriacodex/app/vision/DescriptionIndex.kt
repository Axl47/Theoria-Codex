package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.DescriptionVector
import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DescriptionIndex(
    private val store: VisualModelStore,
    private val vectors: DescriptionVectorRepository,
    private val pictures: PictureSource,
    scope: CoroutineScope,
    private val failPreviews: suspend (Collection<PostId>) -> Unit = {},
    openModel: (File) -> ClipImageModel = ::ClipImageEncoder,
) : PictureIndex {
    private val holder = ModelHolder(scope) { openModel(store.file(VisualModelSpec.CLIP_IMAGE)) }
    private val commits = Mutex()

    override val ready: StateFlow<Boolean> = store.ready

    override suspend fun pending(limit: Int, skip: Int): List<Post> = vectors.libraryPostsWithoutDescription(store.id, limit, skip)

    override suspend fun analyzeStill(post: Post): PictureResult {
        val installation = store.installation.value ?: return PictureResult.Unavailable
        if (!pictures.hasStill(post)) return PictureResult.Unanalysable
        val picture = runCatchingPreservingCancellation { pictures.still(post) }.getOrNull() ?: return PictureResult.Unreachable
        return runCatchingPreservingCancellation {
            PictureResult.Analysed(emptyList(), PictureEmbedding.encode(holder.use { it.embed(picture) }))
        }.getOrElse { error ->
            Diagnostics.report("vision", "The description model could not read a picture", error)
            if (error is ModelExhausted) return PictureResult.Unavailable
            if (error !is ModelLoadFailed) return PictureResult.Unanalysable
            holder.release()
            store.intact(installation)
            PictureResult.Unavailable
        }
    }

    override suspend fun unreachable(posts: List<PostId>): Boolean {
        failPreviews(posts)
        return true
    }

    @OptIn(VisionCommit::class)
    override suspend fun store(results: Map<Post, PictureResult>): Boolean = commits.withLock {
        if (store.states.value != ModelState.Ready) return@withLock false
        val entries = results.mapNotNull { (post, result) ->
            when (result) {
                is PictureResult.Analysed -> DescriptionVector(post.id, store.id, result.embedding)
                PictureResult.Unanalysable -> DescriptionVector(post.id, store.id, null)
                PictureResult.Unreachable, PictureResult.Unavailable -> null
            }
        }
        vectors.putDescriptions(entries)
        true
    }

    @OptIn(VisionCommit::class)
    suspend fun forget() = commits.withLock {
        holder.release()
        vectors.clearDescriptions()
    }

    @OptIn(VisionCommit::class)
    suspend fun reconcile() = commits.withLock {
        vectors.clearDescriptions(keepModelId = store.id.takeIf { store.states.value == ModelState.Ready })
    }

    suspend fun release() = holder.release()
}
