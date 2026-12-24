package com.theoriacodex.app.codex

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.coroutines.mapConcurrent
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.foldedByFile
import com.theoriacodex.app.feed.CachedFirstPage
import com.theoriacodex.app.feed.withPictureHashOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LiveCodexFeedState(
    val cards: FeedCards = FeedCards(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val refreshes: Int = 0,
    val canLoadMore: Boolean = false,
    val errors: Map<String, String> = emptyMap(),
    val refreshFailedOnly: Boolean = false,
    val generation: Long = 0,
    val loadedAtEpochMs: Long? = null,
    val kept: CachedFirstPage = CachedFirstPage.NONE,
) {
    val posts: List<Post> get() = cards.posts
    val copies: Map<PostId, Set<PostId>> get() = cards.copies
}

fun LiveCodexFeedState.predates(marks: Collection<NewPostMarks>): Boolean = predates(marks.newestCheck())

private fun LiveCodexFeedState.predates(check: Long?): Boolean {
    val loadedAt = loadedAtEpochMs ?: return false
    return check != null && check > loadedAt
}

private fun Collection<NewPostMarks>.newestCheck(): Long? = filter { it.newPostCount > 0 }.maxOfOrNull { it.checkedAtEpochMs ?: 0 }

@Composable
fun rememberNewPostsReload(
    owner: LiveCodexFeedOwner,
    feed: LiveCodexFeedState,
    marks: Collection<NewPostMarks>,
    followNewMarks: Boolean = false,
): Boolean {
    val latest = marks.newestCheck()
    val opened by rememberSaveable { mutableStateOf(latest) }
    val check = if (followNewMarks) latest else opened
    var attempted by rememberSaveable { mutableStateOf<Long?>(null) }
    val pending = attempted != check && feed.predates(check)
    LaunchedEffect(owner, check, pending, feed.refreshing) {
        if (!pending || feed.refreshing) return@LaunchedEffect
        attempted = check
        owner.refresh()
    }
    return pending
}

interface LiveCodexFeedOwner {
    val state: StateFlow<LiveCodexFeedState>
    val relatedState: StateFlow<RelatedPostsUiState>
    val related: RelatedPostsRouteController
    fun refresh()
    fun loadMore()
    fun retry()
    fun keptScrolled() = Unit
}

internal interface LiveCodexBranch {
    val id: String
    val posts: List<Post>
    val listed: List<Post> get() = posts
    val canLoadMore: Boolean
    val error: String?
}

internal class LiveCodexFeedController<B : LiveCodexBranch>(
    private val scope: CoroutineScope,
    private val fetch: suspend (B, Boolean) -> B,
    private val cacheCover: suspend (Post) -> Unit,
    relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
    private val keptPage: KeptShelfPage = KeptShelfPage.None,
    private val learnKept: (List<Post>) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(LiveCodexFeedState())
    val state = mutableState.asStateFlow()
    private val branches = linkedMapOf<String, B>()
    private var job: Job? = null
    private var generation = 0L
    private var coverPostId: PostId? = null
    private var loadedAt: Long? = null
    private var previousBranches: Map<String, B>? = null
    private var previousLoadedAt: Long? = null
    private var refreshErrors = emptyMap<String, String>()
    private var refreshes = 0
    private val loadedOnce = mutableSetOf<String>()
    private val slots = LinkedHashMap<PostId, FeedSlot>()
    private var batch = 0
    private var coverSort = CodexSortMode.NEWEST_SAVED
    private var coverUsage = emptyMap<String, CodexUsage>()
    private var coverDurations = emptyMap<PostId, Long>()
    private val kept = KeptShelf()
    private var waitedFor = -1L
    private var pagedMore = false
    private var writes: Job? = null
    private val mutableRelated = MutableStateFlow<RelatedPostsUiState>(RelatedPostsUiState.Idle)
    val relatedState = mutableRelated.asStateFlow()
    val related = RelatedPostsRouteController(
        scope = scope,
        loader = relatedPostsLoader,
        currentState = { mutableRelated.value },
        canonicalPosts = { sortCodexPosts(state.value.posts, coverSort, coverUsage, coverDurations) },
        copies = { state.value.copies },
        updateState = { mutableRelated.value = it },
    )

    fun updateSort(
        sort: CodexSortMode,
        usage: Map<String, CodexUsage> = emptyMap(),
        durations: Map<PostId, Long> = emptyMap(),
    ) {
        coverDurations = durations
        if (coverSort == sort && coverUsage == usage) return
        val flipped = (coverSort == CodexSortMode.OLDEST_SAVED) != (sort == CodexSortMode.OLDEST_SAVED)
        coverSort = sort
        coverUsage = usage
        if (flipped) mutableState.value = state.value.run { copy(cards = cards.copy(posts = posts.sortedWith(feedOrder()))) }
        related.clear("live codex re-sorted")
        scope.launch { cacheFirstPost(generation, root = true) }
    }

    fun reset(initial: List<B>, key: KeptShelfKey? = null, allowed: (Post) -> Boolean = { true }) {
        val reads = kept.begin(key, allowed, reads = initial.isNotEmpty())
        pagedMore = false
        job?.cancel()
        related.clear("live codex reset")
        generation++
        coverPostId = null
        previousBranches = null
        refreshErrors = emptyMap()
        loadedOnce.clear()
        slots.clear()
        loadedAt = System.currentTimeMillis()
        branches.clear()
        initial.associateByTo(branches) { it.id }
        mutableState.value = if (kept.shows) keptState(loading = true)
        else LiveCodexFeedState(refreshes = refreshes, generation = generation, loadedAtEpochMs = loadedAt)
        if (reads && key != null) readKept(key)
        load(branches.keys.toList(), retry = false, initial = true)
    }

    fun reload(initial: List<B>, only: Set<String>? = null) {
        val fresh = initial.filter { only == null || it.id in only }
        if (previousBranches != null || fresh.isEmpty()) return
        previousBranches = LinkedHashMap(branches)
        previousLoadedAt = loadedAt
        if (only == null) pagedMore = false
        job?.cancel()
        related.clear("live codex reloaded")
        generation++
        loadedAt = System.currentTimeMillis()
        if (only == null) branches.clear()
        fresh.forEach { branches[it.id] = it }
        load(fresh.map { it.id }, retry = false, reloading = true)
    }

    fun loadMore() {
        if (state.value.loading || kept.shows) return
        val more = branches.values.filter { it.canLoadMore }.map { it.id }
        if (more.isNotEmpty()) pagedMore = true
        load(more, retry = false)
    }

    fun retry(initial: List<B>) {
        if (state.value.loading) return
        val failed = branches.values.filter { it.error != null }.map { it.id }
        if (refreshErrors.isNotEmpty()) reload(initial, only = refreshErrors.keys)
        else load(failed, retry = true)
    }

    private fun load(ids: List<String>, retry: Boolean, initial: Boolean = false, reloading: Boolean = false) {
        if (ids.isEmpty()) return
        val admitted = ++generation
        batch = slots.values.maxOfOrNull(FeedSlot::batch)?.plus(1) ?: 0
        mutableState.value = state.value.copy(loading = true, refreshing = previousBranches != null, generation = generation)
        job = scope.launch {
            val wait = if (initial && kept.key != null) launch { waitForKeptAnswers(admitted) } else null
            try {
                ids.mapConcurrent(concurrency = 2) { id -> fetchBranch(id, retry, admitted, progressive = initial) }
                if (generation == admitted) settle(admitted, ids, initial, reloading)
            } finally {
                wait?.cancel()
                if (generation == admitted) end(reloading, firstPage = initial || reloading || retry)
            }
        }
    }

    private suspend fun settle(admitted: Long, ids: List<String>, initial: Boolean, reloading: Boolean) {
        if (reloading) {
            finishReload(admitted, ids)
        } else {
            settleKept(final = true)
            publish(loading = true)
            cacheFirstPost(admitted, root = initial)
        }
    }

    private fun end(reloading: Boolean, firstPage: Boolean) {
        if (reloading) previousBranches = null
        publish(loading = false)
        if (firstPage && !pagedMore && refreshErrors.isEmpty() && answered(final = true)) rememberPage()
    }

    private suspend fun fetchBranch(id: String, retry: Boolean, admitted: Long, progressive: Boolean) {
        val branch = branches[id] ?: return
        val result = fetch(branch, retry)
        if (generation != admitted) return
        branches[id] = result
        if (result.error == null) loadedOnce += id
        if (!progressive) return
        if (kept.page == CachedFirstPage.SCROLLED || waitedFor == admitted) settleKept(final = false)
        publish(loading = true)
        cacheFirstPost(admitted, root = true)
    }

    private suspend fun finishReload(admitted: Long, reloaded: List<String>) {
        val previous = previousBranches.orEmpty()
        val failed = reloaded.filter { id -> id in previous && branches.getValue(id).run { posts.isEmpty() && error != null } }
        refreshErrors = failed.associateWith { id -> checkNotNull(branches.getValue(id).error) }
        failed.forEach { branches[it] = previous.getValue(it) }
        settleKept(final = true)
        if (!kept.shows) refreshes++
        if (reloaded.any { branches.getValue(it).error != null } || failed.isNotEmpty()) loadedAt = previousLoadedAt
        if (reloaded.any { branches.getValue(it).error == null }) kept.forgetLeft()
        val unchanged = branches.keys - reloaded.toSet() + failed
        slots.keys.retainAll(unchanged.flatMapTo(kept.left.mapTo(HashSet(), Post::id)) { id -> branches.getValue(id).posts.map(Post::id) })
        batch = 0
        publish(loading = true)
        cacheFirstPost(admitted, root = true)
    }

    fun keptScrolled() {
        if (!kept.scrolled()) return
        if (previousBranches == null && settleKept(final = false)) {
            publish(state.value.loading)
            val admitted = generation
            scope.launch { cacheFirstPost(admitted, root = true) }
        } else {
            mutableState.value = state.value.copy(kept = kept.page)
        }
    }

    private fun readKept(key: KeptShelfKey) {
        scope.launch {
            val posts = keptPage.load(key)
            kept.read(key, posts, admitted = !answered(final = !state.value.loading))
            if (kept.page == CachedFirstPage.NONE) return@launch
            learnKept(posts)
            if (kept.shows) mutableState.value = keptState(state.value.loading)
        }
    }

    private suspend fun waitForKeptAnswers(admitted: Long) {
        delay(KEPT_WAIT_MS)
        waitedFor = admitted
        if (generation == admitted && settleKept(final = false)) {
            publish(loading = true)
            cacheFirstPost(admitted, root = true)
        }
    }

    private fun answered(final: Boolean) = loadedOnce.isNotEmpty() &&
        (branches.values.any { it.posts.isNotEmpty() } || final && branches.values.none { it.error != null })

    private fun settleKept(final: Boolean): Boolean {
        if (!kept.shows || !answered(final)) return false
        if (kept.page == CachedFirstPage.SCROLLED) {
            val shown = kept.visible.sortedWith(feedOrder())
            shown.forEach { post -> slots[post.id] = FeedSlot(KEPT_BATCH, post.createdAtEpochMs) }
            kept.leave(shown)
        } else {
            refreshes++
            related.clear("kept page replaced")
            kept.end()
        }
        return true
    }

    private fun rememberPage() {
        val key = kept.key ?: return
        val page = branches.values.flatMap { it.listed }.sortedByDescending { it.createdAtEpochMs ?: 0 }.foldedByFile().run { posts + folded }
        val previous = writes
        writes = scope.launch {
            previous?.join()
            keptPage.save(key, page)
        }
    }

    private fun keptState(loading: Boolean): LiveCodexFeedState {
        val errors = if (loading) emptyMap() else errors(loadErrors())
        return LiveCodexFeedState(
            cards = kept.visible.sortedWith(feedOrder()).foldedByFile(),
            loading = loading,
            refreshing = loading && previousBranches != null,
            refreshes = refreshes,
            errors = errors,
            refreshFailedOnly = errors.isNotEmpty(),
            generation = generation,
            loadedAtEpochMs = loadedAt,
            kept = kept.page,
        )
    }

    private suspend fun cacheFirstPost(admitted: Long, root: Boolean) {
        if (kept.shows) return
        if (generation != admitted || (!root && coverPostId != null)) return
        val post = sortCodexPosts(state.value.posts, coverSort, coverUsage, coverDurations).firstOrNull() ?: return
        if (post.id == coverPostId || (!root && coverPostId != null)) return
        coverPostId = post.id
        val result = runCatchingPreservingCancellation { cacheCover(post) }
        if (result.isFailure && generation == admitted && coverPostId == post.id) coverPostId = null
    }

    private fun publish(loading: Boolean) {
        if (kept.shows) {
            mutableState.value = keptState(loading)
            return
        }
        val shown = slots.keys.withIndex().associate { (rank, id) -> id to rank }
        val left = kept.left.associateBy(Post::id)
        val fresh = branches.values.flatMap { it.listed }.map { post -> left[post.id]?.let(post::withPictureHashOf) ?: post }
        val freshIds = fresh.mapTo(HashSet(), Post::id)
        val listed = (fresh + kept.left.filter { it.id !in freshIds && kept.allows(it) }).sortedBy { shown[it.id] ?: Int.MAX_VALUE }
        val cards = listed.foldedByFile()
        cards.posts.forEach { post -> slots.getOrPut(post.id) { FeedSlot(batch, post.createdAtEpochMs) } }
        if (cards.posts.isNotEmpty()) kept.end()
        val loadErrors = loadErrors()
        val errors = errors(loadErrors)
        mutableState.value = LiveCodexFeedState(
            cards = cards.copy(posts = cards.posts.sortedWith(feedOrder())),
            loading = loading,
            refreshing = loading && previousBranches != null,
            refreshes = refreshes,
            canLoadMore = branches.values.any { it.canLoadMore },
            errors = errors,
            refreshFailedOnly = loadErrors.isEmpty() && errors.isNotEmpty() && errors.keys.all(loadedOnce::contains),
            generation = generation,
            loadedAtEpochMs = loadedAt,
        )
    }

    private fun loadErrors() = branches.values.mapNotNull { branch -> branch.error?.let { branch.id to it } }.toMap()

    private fun errors(loadErrors: Map<String, String>) = loadErrors + refreshErrors.filterKeys { it in branches }

    private fun feedOrder(): Comparator<Post> {
        val slot = { post: Post -> slots[post.id] ?: FeedSlot(0, post.createdAtEpochMs) }
        val date: Comparator<Post> = if (coverSort == CodexSortMode.OLDEST_SAVED) {
            compareBy { slot(it).createdAtEpochMs }
        } else {
            compareByDescending { slot(it).createdAtEpochMs }
        }
        return compareBy<Post> { slot(it).batch }.then(date)
    }
}

private data class FeedSlot(val batch: Int, val createdAtEpochMs: Long?)

private const val KEPT_BATCH = -1
private const val KEPT_WAIT_MS = 5_000L
