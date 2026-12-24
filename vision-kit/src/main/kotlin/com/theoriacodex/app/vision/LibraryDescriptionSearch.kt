package com.theoriacodex.app.vision

import com.theoriacodex.data.repository.DescriptionVectorRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Post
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class LibraryDescriptionSearch(
    private val store: VisualModelStore,
    private val vectors: DescriptionVectorRepository,
    private val tags: suspend () -> PredictedTagIndex,
    scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val pageSize: Int = PAGE_SIZE,
    private val look: suspend (Post) -> PictureResult = { PictureResult.Unavailable },
    openModel: (model: File, merges: File) -> ClipTextModel = ::ClipTextEncoder,
) : DescriptionSearch {
    override val ready: StateFlow<Boolean> = store.ready

    private val holder = ModelHolder(scope) { openModel(store.file(VisualModelSpec.CLIP_TEXT), store.file(VisualModelSpec.CLIP_MERGES)) }

    override suspend fun rank(phrase: String, scope: LibraryScope): PhraseRank = withContext(dispatcher) {
        val installation = store.installation.value ?: return@withContext PhraseRank.Unavailable
        val embedding = runCatchingPreservingCancellation { holder.use { it.embed(phrase) } }
            .getOrElse { error -> return@withContext unreadable(error, installation) }
        val query = PictureVector.of(PictureEmbedding.encode(embedding)) ?: return@withContext PhraseRank.Failed
        val ranked = runCatchingPreservingCancellation {
            val tagTerm = DescriptionRanking.tagTerm(phrase, tags())
            val notSearched = vectors.undescribed(scope, installation.modelId)
            val cosines = cosines(query, scope, installation.modelId)
            PhraseRank.Ranked(DescriptionRanking.scores(cosines, tagTerm), DescriptionRanking.shown(cosines.size), notSearched)
        }.getOrElse { error ->
            Diagnostics.report("vision", "The description index could not be read", error)
            return@withContext PhraseRank.Failed
        }
        if (store.installation.value != installation) PhraseRank.Unavailable else ranked
    }

    private val reading = Mutex()
    private val looking = Semaphore(LOOKS_AT_ONCE)
    private var phraseRead: Pair<String, PictureVector?>? = null

    override suspend fun fit(phrase: String, post: Post): Float? = withContext(dispatcher) {
        val wanted = reading.withLock { phraseRead?.takeIf { it.first == phrase } ?: (phrase to read(phrase)).also { phraseRead = it } }.second
        val picture = wanted?.let { looking.withPermit { look(post) } } as? PictureResult.Analysed
        picture?.let { PictureVector.of(it.embedding) }?.let(wanted::likeness)
    }

    private suspend fun read(phrase: String): PictureVector? {
        val installation = store.installation.value ?: return null
        val embedding = runCatchingPreservingCancellation { holder.use { it.embed(phrase) } }.getOrElse { error ->
            unreadable(error, installation)
            return null
        }
        holder.release()
        return PictureVector.of(PictureEmbedding.encode(embedding))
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
        const val LOOKS_AT_ONCE = 6
    }
}
