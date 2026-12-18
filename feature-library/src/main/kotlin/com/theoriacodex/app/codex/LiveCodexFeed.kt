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
import com.theoriacodex.domain.model.groupedByFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LiveCodexFeedState(
    val posts: List<Post> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val refreshes: Int = 0,
    val canLoadMore: Boolean = false,
    val errors: Map<String, String> = emptyMap(),
    val refreshFailedOnly: Boolean = false,
    val generation: Long = 0,
    val loadedAtEpochMs: Long? = null,
    val represents: Map<PostId, Set<PostId>> = emptyMap(),
    val kept: KeptPage = KeptPage.NONE,
)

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
    private var keptBranches: Map<String, B>? = null
    private var keptLoadedAt: Long? = null
    private var refreshErrors = emptyMap<String, String>()
    private var refreshes = 0
    private val loadedOnce = mutableSetOf<String>()
    private val slots = LinkedHashMap<PostId, FeedSlot>()
    private var batch = 0
    private var coverSort = CodexSortMode.NEWEST_SAVED
    private var coverUsage = emptyMap<String, CodexUsage>()
    private var coverDurations = emptyMap<PostId, Long>()
    private var keptKey: KeptShelfKey? = null
    private var keptAllowed: (Post) -> Boolean = { true }
    private var keptPosts = emptyList<Post>()
    private var keptMode = KeptPage.NONE
    private var keptLeft = emptyList<Post>()
    private var awaitingFresh = false
    private var keptRead = false
    private var freshShown = false
    private var pagedMore = false
    private var keptWait: Job? = null
    private var keptWaitOver = false
    private var writes: Job? = null
    private val showsKept get() = keptMode != KeptPage.NONE && visibleKept().isNotEmpty()
    private val mutableRelated = MutableStateFlow<RelatedPostsUiState>(RelatedPostsUiState.Idle)
    val relatedState = mutableRelated.asStateFlow()
    val related = RelatedPostsRouteController(
        scope = scope,
        loader = relatedPostsLoader,
        currentState = { mutableRelated.value },
        canonicalPosts = { sortCodexPosts(state.value.posts, coverSort, coverUsage, coverDurations) },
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
        if (flipped) mutableState.value = state.value.copy(posts = state.value.posts.sortedWith(feedOrder()))
        related.clear("live codex re-sorted")
        scope.launch { cacheFirstPost(generation, root = true) }
    }

    fun reset(initial: List<B>, key: KeptShelfKey? = null, allowed: (Post) -> Boolean = { true }) {
        if (key != keptKey || keptWait == null) {
            dropKept()
            keptWait?.cancel()
            keptWaitOver = false
            keptWait = key?.let { waitForKeptAnswers() }
        }
        keptKey = key
        keptAllowed = allowed
        keptLeft = emptyList()
        awaitingFresh = true
        pagedMore = false
        job?.cancel()
        related.clear("live codex reset")
        generation++
        coverPostId = null
        keptBranches = null
        refreshErrors = emptyMap()
        loadedOnce.clear()
        slots.clear()
        loadedAt = System.currentTimeMillis()
        branches.clear()
        initial.associateByTo(branches) { it.id }
        mutableState.value = if (showsKept) keptState(loading = true)
        else LiveCodexFeedState(refreshes = refreshes, generation = generation, loadedAtEpochMs = loadedAt)
        if (key != null && !keptRead && initial.isNotEmpty()) {
            keptRead = true
            readKept(key)
        }
        load(branches.keys.toList(), retry = false, initial = true)
    }

    fun reload(initial: List<B>, only: Set<String>? = null) {
        val fresh = initial.filter { only == null || it.id in only }
        if (keptBranches != null || fresh.isEmpty()) return
        keptBranches = LinkedHashMap(branches)
        keptLoadedAt = loadedAt
        if (keptMode == KeptPage.SCROLLED) keptMode = KeptPage.SHOWN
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
        if (state.value.loading || showsKept) return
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
        mutableState.value = state.value.copy(loading = true, refreshing = keptBranches != null, generation = generation)
        job = scope.launch {
            try {
                ids.mapConcurrent(concurrency = 2) { id -> fetchBranch(id, retry, admitted, progressive = initial) }
                if (generation == admitted) settle(admitted, ids, initial, reloading)
            } finally {
                if (generation == admitted) end(reloading, firstPage = initial || reloading || retry)
            }
        }
    }

    private suspend fun settle(admitted: Long, ids: List<String>, initial: Boolean, reloading: Boolean) {
        settleKept(final = true)
        if (reloading) {
            finishReload(admitted, ids)
        } else {
            publish(loading = true)
            cacheFirstPost(admitted, root = initial)
        }
    }

    private fun end(reloading: Boolean, firstPage: Boolean) {
        if (reloading) keptBranches = null
        publish(loading = false)
        if (firstPage && !awaitingFresh && !pagedMore) rememberPage()
    }

    private suspend fun fetchBranch(id: String, retry: Boolean, admitted: Long, progressive: Boolean) {
        val branch = branches[id] ?: return
        val result = fetch(branch, retry)
        if (generation != admitted) return
        branches[id] = result
        if (result.error == null) loadedOnce += id
        if (!progressive) return
        if (keptMode == KeptPage.SCROLLED || keptWaitOver) settleKept(final = false)
        publish(loading = true)
        cacheFirstPost(admitted, root = true)
    }

    private suspend fun finishReload(admitted: Long, reloaded: List<String>) {
        refreshes++
        val kept = keptBranches.orEmpty()
        val failed = reloaded.filter { id -> id in kept && branches.getValue(id).run { posts.isEmpty() && error != null } }
        refreshErrors = failed.associateWith { id -> checkNotNull(branches.getValue(id).error) }
        failed.forEach { branches[it] = kept.getValue(it) }
        if (reloaded.any { branches.getValue(it).error != null } || failed.isNotEmpty()) loadedAt = keptLoadedAt
        if (reloaded.any { branches.getValue(it).error == null }) keptLeft = emptyList()
        val unchanged = branches.keys - reloaded.toSet() + failed
        slots.keys.retainAll(unchanged.flatMapTo(keptLeft.mapTo(HashSet(), Post::id)) { id -> branches.getValue(id).posts.map(Post::id) })
        batch = 0
        publish(loading = true)
        cacheFirstPost(admitted, root = true)
    }

    fun keptScrolled() {
        if (!showsKept || keptMode != KeptPage.SHOWN) return
        keptMode = KeptPage.SCROLLED
        mutableState.value = state.value.copy(kept = keptMode)
    }

    private fun visibleKept() = keptPosts.filter(keptAllowed)

    private fun readKept(key: KeptShelfKey) {
        scope.launch {
            val posts = keptPage.load(key)
            if (key != keptKey || !awaitingFresh || freshShown || posts.isEmpty()) return@launch
            keptPosts = posts
            keptMode = KeptPage.SHOWN
            learnKept(posts)
            if (showsKept) mutableState.value = keptState(state.value.loading)
        }
    }

    private fun waitForKeptAnswers() = scope.launch {
        delay(KEPT_WAIT_MS)
        keptWaitOver = true
        if (settleKept(final = false)) {
            publish(state.value.loading)
            cacheFirstPost(generation, root = true)
        }
    }

    private fun settleKept(final: Boolean): Boolean {
        if (!awaitingFresh || loadedOnce.isEmpty()) return false
        val fresh = branches.values.flatMap { it.posts }
        if (fresh.isEmpty() && (!final || branches.values.any { it.error != null })) return false
        awaitingFresh = false
        freshShown = true
        if (showsKept && keptMode == KeptPage.SCROLLED) {
            val shown = visibleKept().sortedWith(feedOrder())
            val freshIds = fresh.mapTo(HashSet(), Post::id)
            shown.forEach { post -> slots[post.id] = FeedSlot(KEPT_BATCH, post.createdAtEpochMs) }
            keptLeft = shown.filter { it.id !in freshIds }
        } else if (showsKept) {
            refreshes++
            related.clear("kept page replaced")
        }
        dropKept()
        return true
    }

    private fun dropKept() {
        keptPosts = emptyList()
        keptMode = KeptPage.NONE
    }

    private fun rememberPage() {
        val key = keptKey ?: return
        val page = branches.values.flatMap { it.posts }.groupedByFile().kept.sortedByDescending { it.createdAtEpochMs ?: 0 }
        val previous = writes
        writes = scope.launch {
            previous?.join()
            keptPage.save(key, page)
        }
    }

    private fun keptState(loading: Boolean): LiveCodexFeedState {
        val errors = if (loading) emptyMap() else branches.values.mapNotNull { branch -> branch.error?.let { branch.id to it } }.toMap()
        return LiveCodexFeedState(
            posts = visibleKept().sortedWith(feedOrder()),
            loading = loading,
            refreshing = loading && keptBranches != null,
            refreshes = refreshes,
            errors = errors,
            refreshFailedOnly = errors.isNotEmpty(),
            generation = generation,
            loadedAtEpochMs = loadedAt,
            kept = keptMode,
        )
    }

    private suspend fun cacheFirstPost(admitted: Long, root: Boolean) {
        if (showsKept) return
        if (generation != admitted || (!root && coverPostId != null)) return
        val post = sortCodexPosts(state.value.posts, coverSort, coverUsage, coverDurations).firstOrNull() ?: return
        if (post.id == coverPostId || (!root && coverPostId != null)) return
        coverPostId = post.id
        val result = runCatchingPreservingCancellation { cacheCover(post) }
        if (result.isFailure && generation == admitted && coverPostId == post.id) coverPostId = null
    }

    private fun publish(loading: Boolean) {
        if (showsKept) {
            mutableState.value = keptState(loading)
            return
        }
        val shown = slots.keys.withIndex().associate { (rank, id) -> id to rank }
        val fresh = branches.values.flatMap { it.posts }
        val freshIds = fresh.mapTo(HashSet(), Post::id)
        val grouped = (fresh + keptLeft.filter { it.id !in freshIds && keptAllowed(it) }).sortedBy { shown[it.id] ?: Int.MAX_VALUE }.groupedByFile()
        val posts = grouped.kept
        posts.forEach { post -> slots.getOrPut(post.id) { FeedSlot(batch, post.createdAtEpochMs) } }
        if (posts.isNotEmpty()) {
            freshShown = true
            dropKept()
        }
        val loadErrors = branches.values.mapNotNull { branch -> branch.error?.let { branch.id to it } }.toMap()
        val errors = loadErrors + refreshErrors.filterKeys { it in branches }
        mutableState.value = LiveCodexFeedState(
            posts = posts.sortedWith(feedOrder()),
            loading = loading,
            refreshing = loading && keptBranches != null,
            refreshes = refreshes,
            canLoadMore = branches.values.any { it.canLoadMore },
            errors = errors,
            refreshFailedOnly = loadErrors.isEmpty() && errors.isNotEmpty() && errors.keys.all(loadedOnce::contains),
            generation = generation,
            loadedAtEpochMs = loadedAt,
            represents = grouped.folded,
        )
    }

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
