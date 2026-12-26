package com.theoriacodex.app.vision

import android.os.Trace
import android.graphics.Bitmap
import com.theoriacodex.data.repository.PictureVision
import com.theoriacodex.data.repository.VisionCommit
import com.theoriacodex.data.repository.VisionFrames
import com.theoriacodex.data.repository.VisualSignatureRepository
import com.theoriacodex.domain.coroutines.SharedFlights
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val LIBRARY_SETTLE_MS = 2_000L

sealed interface PictureResult {
    class Analysed(val tags: List<PredictedTag>, val embedding: ByteArray) : PictureResult

    data object Unanalysable : PictureResult

    data object Unreachable : PictureResult

    data object Unavailable : PictureResult
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class PictureTagger(
    private val store: VisualModelStore,
    private val signatures: VisualSignatureRepository,
    private val pictures: PictureSource,
    scope: CoroutineScope,
    openModel: (File, Int) -> PictureModel = { file, size ->
        Trace.beginSection("TheoriaVisionModelLoad")
        try {
            WdTaggerRunner(file, size)
        } finally {
            Trace.endSection()
        }
    },
) : PictureTags, PictureIndex {
    private val vocabularyLock = Mutex()
    private var vocabulary: TagVocabulary? = null
    private val looks = SharedFlights<PostId, PictureResult>(scope)
    private val holder = ModelHolder(scope, onClose = looks::cancelOrphans) {
        openModel(store.file(VisualModelSpec.WD_MODEL), checkNotNull(vocabulary).size)
    }
    private val session = SessionAnalyses()

    private val commits = Mutex()
    private val storedTags = StoredPictureTags(signatures)

    val modelId: String get() = store.id

    override val ready: StateFlow<Boolean> = store.ready

    override val library: StateFlow<PredictedTagIndex> = ready.flatMapLatest { ready ->
        if (!ready) flowOf(PredictedTagIndex.Empty) else combine(stored(), flow { emit(baseRates()) }, ::PredictedTagIndex)
    }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, PredictedTagIndex.Empty)

    override suspend fun loadedLibrary(): PredictedTagIndex {
        val installation = store.installation.value ?: return PredictedTagIndex.Empty
        val index = library.value.takeIf { it !== PredictedTagIndex.Empty } ?: PredictedTagIndex(signatures.predictedTags(store.id), baseRates())
        return if (store.installation.value == installation) index else PredictedTagIndex.Empty
    }

    @OptIn(VisionCommit::class)
    suspend fun reconcile() = store.settled { installed ->
        commits.withLock {
            if (!installed) clearStoredVision()
        }
    }

    override fun known(id: PostId): List<PredictedTag>? {
        if (!ready.value) return null
        library.value[id]?.let { return it }
        return when (val result = session[id]) {
            is PictureResult.Analysed -> result.tags
            PictureResult.Unanalysable -> emptyList()
            else -> null
        }
    }

    override suspend fun prepare() {
        if (!ready.value) return
        runCatchingPreservingCancellation {
            vocabulary()
            holder.use { }
        }
    }

    override suspend fun pending(limit: Int, skip: Int): List<Post> = signatures.libraryPostsWithoutVision(store.id, limit, skip)

    override suspend fun analyzeStill(post: Post): PictureResult = analyze(post, remember = false)

    override suspend fun unreachable(posts: List<PostId>): Boolean {
        signatures.failPreviews(posts)
        return true
    }

    private fun stored(): Flow<Map<PostId, List<PredictedTag>>> {
        var first = true
        var loaded = false
        return signatures.observeVisionChanges().debounce { if (first.also { first = false }) 0L else LIBRARY_SETTLE_MS }
            .map { commits.withLock { if (loaded.also { loaded = true }) storedTags.reconcile(store.id) else storedTags.load(store.id) } }
            .distinctUntilChanged()
    }

    suspend fun analyze(post: Post, remember: Boolean = true): PictureResult {
        session[post.id]?.let { return it }
        if (!ready.value) return PictureResult.Unavailable
        return when {
            !pictures.hasStill(post) -> if (remember) remember(post, PictureResult.Unanalysable) else PictureResult.Unanalysable
            remember -> looks.share(post.id) { session[post.id] ?: remember(post, read(post)) }
            else -> read(post)
        }
    }

    private suspend fun remember(post: Post, result: PictureResult): PictureResult {
        if (result == PictureResult.Unavailable || result == PictureResult.Unreachable) return result
        return commits.withLock {
            if (ready.value) result.also { session[post.id] = result } else PictureResult.Unavailable
        }
    }

    suspend fun analyzePicture(picture: Bitmap): PictureResult {
        if (!ready.value) return PictureResult.Unavailable
        val result = analyzePictures(listOf(WeightedPicture(picture, 1)))
        return if (ready.value) result else PictureResult.Unavailable
    }

    suspend fun analyzeFrames(post: Post): PictureResult {
        if (!ready.value) return PictureResult.Unavailable
        if (!pictures.plays(post)) return PictureResult.Unanalysable
        val frames = when (val read = pictures.frames(post)) {
            is PostFrames.Read -> read.frames
            PostFrames.Unreadable -> return PictureResult.Unanalysable
            PostFrames.Unreachable -> return PictureResult.Unreachable
        }
        val still = if (pictures.hasStill(post)) runCatchingPreservingCancellation { pictures.still(post) }.getOrNull() else null
        return analyzePictures(distinctPictures(listOfNotNull(still) + frames))
    }

    override suspend fun look(post: Post): PictureLook {
        library.value[post.id]?.let { return PictureLook.Seen(it) }
        return when (val result = analyze(post)) {
            is PictureResult.Analysed -> PictureLook.Seen(result.tags)
            PictureResult.Unanalysable -> PictureLook.Seen(emptyList())
            PictureResult.Unreachable -> PictureLook.Unseen
            PictureResult.Unavailable -> PictureLook.Blind
        }
    }

    fun remembered(postId: PostId): PictureResult? = session[postId]

    suspend fun baseRates(): Map<String, Double> =
        if (!ready.value) emptyMap() else runCatchingPreservingCancellation { vocabulary().baseRates().mapKeys { normalizeMatchToken(it.key) } }.getOrDefault(emptyMap())

    suspend fun release() = holder.release()

    @OptIn(VisionCommit::class)
    suspend fun forget() = commits.withLock {
        release()
        vocabularyLock.withLock { vocabulary = null }
        session.clear()
        clearStoredVision()
    }

    @OptIn(VisionCommit::class)
    override suspend fun store(results: Map<Post, PictureResult>): Boolean = commits.withLock {
        if (!ready.value) return@withLock false
        val visions = results.mapNotNull { (post, result) ->
            val frames = if (pictures.plays(post)) VisionFrames.WANTED else VisionFrames.NONE
            when (result) {
                is PictureResult.Analysed -> PictureVision(post.id, store.id, result.embedding, result.tags, frames)
                PictureResult.Unanalysable -> PictureVision(post.id, store.id, embedding = null, tags = null, frames = frames)
                PictureResult.Unreachable, PictureResult.Unavailable -> null
            }
        }
        if (visions.isNotEmpty()) writeVision(visions)
        true
    }

    @OptIn(VisionCommit::class)
    suspend fun playing(posts: List<Post>): List<Post> {
        val (playing, still) = posts.partition(pictures::plays)
        if (still.isNotEmpty()) commits.withLock { if (ready.value) signatures.unwantFrames(still.map(Post::id), store.id) }
        return playing
    }

    @OptIn(VisionCommit::class)
    suspend fun storeFrames(postId: PostId, result: PictureResult): Boolean = commits.withLock {
        if (!ready.value) return@withLock false
        when (result) {
            is PictureResult.Analysed -> writeVision(listOf(PictureVision(postId, store.id, result.embedding, result.tags, VisionFrames.READ)))
            PictureResult.Unreachable -> signatures.failFrames(postId, store.id, permanently = false)
            PictureResult.Unanalysable -> signatures.failFrames(postId, store.id, permanently = true)
            PictureResult.Unavailable -> Unit
        }
        true
    }

    @OptIn(VisionCommit::class)
    private suspend fun writeVision(visions: List<PictureVision>) {
        var applied = false
        try {
            signatures.putVision(visions)
            storedTags.wrote(visions)
            applied = true
        } finally {
            if (!applied) storedTags.invalidate()
        }
    }

    @OptIn(VisionCommit::class)
    private suspend fun clearStoredVision() {
        var cleared = false
        try {
            signatures.clearVision()
            storedTags.cleared()
            cleared = true
        } finally {
            if (!cleared) storedTags.invalidate()
        }
    }

    private suspend fun read(post: Post): PictureResult {
        val picture = runCatchingPreservingCancellation { pictures.still(post) }.getOrNull() ?: return PictureResult.Unreachable
        return analyzePictures(listOf(WeightedPicture(picture, 1)))
    }

    private suspend fun analyzePictures(weighted: List<WeightedPicture>): PictureResult {
        val installation = store.installation.value ?: return PictureResult.Unavailable
        return runCatchingPreservingCancellation {
            val words = vocabulary()
            val analyses = weighted.map { picture -> holder.use { model -> model.analyze(picture.bitmap) } }
            val weights = weighted.map(WeightedPicture::weight)
            PictureResult.Analysed(
                words.predictions(combineScores(analyses.map { it.scores }, weights)),
                PictureEmbedding.encode(combineEmbeddings(analyses.map { it.embedding }, weights)),
            )
        }.getOrElse { error ->
            Diagnostics.report("vision", "The picture tagger could not read a picture", error)
            if (error is ModelLoadFailed) {
                store.intact(installation)
                holder.release()
            }
            if (error is InputUnreadable && vocabulary != null && ready.value) PictureResult.Unanalysable else PictureResult.Unavailable
        }
    }

    private suspend fun vocabulary(): TagVocabulary = vocabularyLock.withLock {
        vocabulary ?: withContext(Dispatchers.IO) {
            try {
                store.file(VisualModelSpec.WD_VOCABULARY).reader().use(TagVocabulary::read)
            } catch (error: Exception) {
                throw ModelLoadFailed(error)
            }
        }.also { vocabulary = it }
    }
}

internal class SessionAnalyses {
    private val byPost = object : LinkedHashMap<PostId, PictureResult>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PostId, PictureResult>) = size > LIMIT
    }

    operator fun get(id: PostId): PictureResult? = synchronized(byPost) { byPost[id] }

    operator fun set(id: PostId, result: PictureResult) = synchronized(byPost) {
        byPost.remove(id)
        byPost[id] = result
    }

    fun clear() = synchronized(byPost) { byPost.clear() }

    companion object {
        const val LIMIT = 2_048
    }
}
