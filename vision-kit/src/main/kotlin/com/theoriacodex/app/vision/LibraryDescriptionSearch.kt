package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.vision.DescriptionSearch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.PhraseRank
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

class LibraryDescriptionSearch(
    private val store: VisualModelStore,
    private val vectors: DescriptionVectorRepository,
    private val tags: () -> PredictedTagIndex,
    scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val pageSize: Int = PAGE_SIZE,
    openModel: (model: File, merges: File) -> ClipTextModel = ::ClipTextEncoder,
) : DescriptionSearch {
    override val ready: StateFlow<Boolean> =
        store.states.map { it == ModelState.Ready }.stateIn(scope, SharingStarted.Eagerly, store.states.value == ModelState.Ready)

    private val holder = ModelHolder(scope) { openModel(store.file(VisualModelSpec.CLIP_TEXT), store.file(VisualModelSpec.CLIP_MERGES)) }

    override suspend fun rank(phrase: String, scope: LibraryScope): PhraseRank = withContext(dispatcher) {
        val installation = store.installation.value ?: return@withContext PhraseRank.Unavailable
        val embedding = runCatchingPreservingCancellation { holder.use { it.embed(phrase) } }
            .getOrElse { error -> return@withContext unreadable(error, installation) }
        val query = PictureVector.of(PictureEmbedding.encode(embedding)) ?: return@withContext PhraseRank.Failed
        val tagTerm = DescriptionRanking.tagTerm(phrase, tags())
        val cosines = runCatchingPreservingCancellation { cosines(query, scope, installation.modelId) }.getOrElse { error ->
            Diagnostics.report("vision", "The description index could not be read", error)
            return@withContext PhraseRank.Failed
        }
        val notSearched = vectors.undescribed(scope, installation.modelId)
        if (store.installation.value != installation) return@withContext PhraseRank.Unavailable
        PhraseRank.Ranked(DescriptionRanking.scores(cosines, tagTerm), DescriptionRanking.shown(cosines.size), notSearched)
    }

    suspend fun release() = holder.release()

    private suspend fun unreadable(error: Throwable, installation: Installation): PhraseRank {
        Diagnostics.report("vision", "The description model could not read a phrase", error)
        if (error !is ModelLoadFailed) return PhraseRank.Failed
        holder.release()
        return if (store.intact(installation)) PhraseRank.Failed else PhraseRank.Unavailable
    }

    private suspend fun cosines(query: PictureVector, scope: LibraryScope, modelId: String): Map<PostId, Float> {
        val cosines = HashMap<PostId, Float>()
        var after = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val page = vectors.descriptions(scope, modelId, after, pageSize)
            page.rows.forEach { row -> PictureVector.of(row.embedding)?.let(query::likeness)?.let { cosines[row.postId] = it } }
            after = page.next ?: return cosines
        }
    }

    private companion object {
        const val PAGE_SIZE = 2_000
    }
}
