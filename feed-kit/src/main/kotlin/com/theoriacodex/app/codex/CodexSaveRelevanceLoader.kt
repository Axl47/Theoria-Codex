package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.ProfileLibraryIds.LIKES_PREFIX
import com.theoriacodex.data.repository.ProfileLibraryIds.VIRTUAL_CODEX_PREFIX
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

val LocalCodexSaveRelevanceLoader = staticCompositionLocalOf<CodexSaveRelevanceLoader?> { null }

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CodexSaveRelevanceLoader(
    repository: CodexRepository,
    private val scope: CoroutineScope,
    private val scoringDispatcher: CoroutineDispatcher = Dispatchers.Default,
    predicted: Flow<PredictedTagIndex> = flowOf(PredictedTagIndex.Empty),
    private val incoming: (PostId) -> List<PredictedTag>? = { null },
    private val likeness: PictureLikeness = PictureLikeness.None,
    observeLibrary: (Set<String>) -> Flow<Map<String, List<Post>>>,
) {
    private val library: SharedFlow<SavedLibrary> = repository.observeCodices()
        .map { codices -> codices.mapTo(linkedSetOf(), Codex::codexId) }
        .distinctUntilChanged()
        .flatMapLatest(observeLibrary)
        .combine(predicted, ::SavedLibrary)
        .flowOn(scoringDispatcher)
        .shareIn(scope, SharingStarted.WhileSubscribed(stopTimeoutMillis = RETAIN_MS), replay = 1)
    private val requests = HashMap<Request, Lookup>()

    fun observe(posts: List<Post>, query: Query?, analyse: Boolean = false): Flow<Map<String, Double>> {
        val request = Request(posts.distinctBy(Post::id), query)
        return flow {
            val lookup = acquire(request, analyse)
            try {
                emitAll(lookup.scores.filterNotNull())
            } finally {
                release(request, lookup, analyse)
            }
        }
    }

    suspend fun warm() {
        library.first()
    }

    fun latest(posts: List<Post>, query: Query?): Map<String, Double> = synchronized(requests) {
        requests[Request(posts.distinctBy(Post::id), query)]?.scores?.value.orEmpty()
    }

    private fun acquire(request: Request, analyse: Boolean): Lookup = synchronized(requests) {
        val existing = requests[request]
        (existing ?: start(request, analyse).also { requests[request] = it }).apply {
            if (analyse && existing != null) analysis.open()
            collectors++
            expiry?.cancel()
            expiry = null
        }
    }

    private fun release(request: Request, lookup: Lookup, analyse: Boolean) = synchronized(requests) {
        if (analyse) lookup.analysis.close()
        if (--lookup.collectors > 0) return@synchronized
        lookup.expiry = scope.launch {
            delay(RETAIN_MS)
            synchronized(requests) {
                if (lookup.collectors == 0 && requests[request] === lookup) {
                    requests.remove(request)
                    lookup.scope.cancel()
                }
            }
        }
    }

    private fun start(request: Request, analyse: Boolean): Lookup {
        val lookupScope = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job]))
        val analysis = Analysis(analyse)
        val scored = library.combine(looks(request.posts, analysis)) { saved, look ->
            val incomingTags = request.posts.mapNotNull { post -> (look.tags[post.id] ?: saved.predicted[post.id])?.let { post.id to it } }
            val predicted = saved.predicted.copy(byPost = incomingTags.toMap())
            CodexSaveRelevance(request.posts, request.query, predicted).takeIf { it.hasSignals || look.visual != null }
                ?.scoreEach(saved, look.visual).orEmpty()
        }.flowOn(scoringDispatcher)
        return Lookup(lookupScope, scored.stateIn(lookupScope, SharingStarted.Eagerly, null), analysis)
    }

    private fun looks(posts: List<Post>, analysis: Analysis): Flow<Look> {
        fun look(visual: Map<String, Double>?) = Look(visual, posts.mapNotNull { post -> incoming(post.id)?.let { post.id to it } }.toMap())
        return combine(likeness.ready, likeness.revision, analysis.upgrades, library) { ready, _, _, saved -> saved.takeIf { ready } }.transformLatest { saved ->
            saved ?: return@transformLatest emit(look(null))
            val targets = saved.codexIds.filterNotTo(HashSet()) { it.startsWith(LIKES_PREFIX) || it.startsWith(VIRTUAL_CODEX_PREFIX) }
            val analyse = analysis.begin()
            val best = runCatchingPreservingCancellation { likeness.saveLikeness(posts, analyse, targets) }.getOrNull()
            if (analyse) analysis.finish()
            emit(look(best?.let(::codexVisualEvidence)))
        }.onStart { emit(look(null)) }.distinctUntilChanged()
    }

    private class Analysis(open: Boolean) {
        private var entries = if (open) 1 else 0
        private var running = false
        val upgrades = MutableStateFlow(0)

        fun open() = synchronized(this) { if (entries++ == 0 && !running) upgrades.value++ }

        fun close() = synchronized(this) { entries-- }

        fun begin(): Boolean = synchronized(this) { (entries > 0 || running).also { running = it } }

        fun finish() = synchronized(this) { running = false }
    }

    private data class Look(val visual: Map<String, Double>?, val tags: Map<PostId, List<PredictedTag>>)

    private data class Request(val posts: List<Post>, val query: Query?)

    private class Lookup(val scope: CoroutineScope, val scores: StateFlow<Map<String, Double>?>, val analysis: Analysis) {
        var collectors = 0
        var expiry: Job? = null
    }
}

@Composable
fun PreloadCodexSaveRelevance(post: Post, query: Query? = null) {
    val loader = LocalCodexSaveRelevanceLoader.current ?: return
    remember(loader, post, query) { loader.observe(listOf(post), query, analyse = true) }
        .collectAsStateWithLifecycle(emptyMap())
}

private const val RETAIN_MS = 5_000L
