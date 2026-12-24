package com.theoriacodex.app.media

import com.theoriacodex.data.repository.CacheRepository
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.OfflinePendingJobStore
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.sources.http.isRateLimitHold
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

class OfflineMediaCoordinator(
    val store: OfflineMediaStore,
    private val scope: CoroutineScope,
    private val resolve: suspend (Post) -> Post,
    private val selectMedia: suspend (Post) -> List<ImageRef>,
    private val acquire: suspend (Post, ImageRef, File) -> Unit,
    private val postTimeoutMs: Long = OFFLINE_POST_TIMEOUT_MS,
    private val pendingStore: OfflinePendingJobStore? = null,
    private val stillWanted: suspend (owner: String, ids: List<PostId>) -> Set<PostId> = { _, ids -> ids.toSet() },
    private val awaitSources: suspend () -> Unit = {},
) {
    private val slots = Semaphore(2)
    private val postLocks = List(16) { Mutex() }
    private val lock = Any()
    private val persistence = Mutex()
    private val active = mutableMapOf<String, Job>()
    private val preparations = mutableMapOf<String, Job>()
    private val removing = mutableMapOf<String, Int>()
    private var clearing = 0
    private val requests = mutableMapOf<String, List<Post>>()
    private val mutableJobs = MutableStateFlow<Map<String, OfflineMediaJob>>(emptyMap())
    val jobs: StateFlow<Map<String, OfflineMediaJob>> = mutableJobs

    init { scope.launch { store.load() } }

    suspend fun recoverPendingJobs() {
        val recovered = com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation { pendingStore?.load().orEmpty() }
        if (recovered.isFailure) {
            update(AUTOMATIC_OFFLINE_OWNER, OfflineMediaJob(0, isRunning = false,
                failureReason = "The offline queue could not be restored. Retry to try again."))
            return
        }
        val retained = recovered.getOrThrow().mapValues { (owner, ids) -> stillWanted(owner, ids) }.filterValues { it.isNotEmpty() }
        val restoredJobs = retained.mapNotNull { (owner, ids) ->
            enqueueOffline(owner, ids.map { id ->
                Post(id, ImageRef(null, null, null), null, pageUrl = null, width = null, height = null,
                    canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null)
            }, start = false)
        }
        restoredJobs.forEach(Job::start)
    }

    private suspend fun checkpoint() {
        val store = pendingStore ?: return
        persistence.withLock {
            val snapshot = synchronized(lock) {
                requests.filterKeys { owner -> mutableJobs.value[owner]?.let { !it.isCancelled && (it.isRunning || it.failedPosts.isNotEmpty()) } == true }
                    .mapValues { (_, posts) -> posts.map(Post::id) }
            }
            store.save(snapshot)
        }
    }

    fun makeAvailableOffline(owner: String, posts: List<Post>) { enqueueOffline(owner, posts, start = true) }

    fun prepare(owner: String, prepare: suspend (start: (List<Post>) -> Unit) -> Unit): Job {
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            prepare { posts ->
                synchronized(lock) {
                    if (preparations[owner] === job && job.isActive) enqueueOffline(owner, posts, start = true)
                }
            }
        }
        synchronized(lock) { preparations.put(owner, job) }?.cancel()
        job.invokeOnCompletion { synchronized(lock) { if (preparations[owner] === job) preparations.remove(owner) } }
        job.start()
        return job
    }

    fun keepOffline(owner: String, posts: List<Post>) {
        val job = jobs.value[owner]
        if (job?.isCancelled == true) {
            synchronized(lock) { requests[owner] = (requests[owner].orEmpty() + posts).distinctBy(Post::id) }
            return
        }
        val scanned = store.snapshot.value
        when {
            job?.isRunning == true || scanned != null && owner in scanned.postsByOwner -> enqueueOffline(owner, posts, start = true, keptFailures = Int.MAX_VALUE)
            scanned == null -> scope.launch { store.load(); keepOffline(owner, posts) }
        }
    }

    private fun enqueueOffline(owner: String, posts: List<Post>, start: Boolean, keptFailures: Int = 0): Job? {
        require(owner.isNotBlank())
        synchronized(lock) {
            if (clearing > 0 || owner in removing) return null
            if (active[owner]?.let { !it.isCompleted && !it.isCancelled } == true) {
                appendToRunningJob(owner, posts)
                return null
            }
            val unique = posts.distinctBy(Post::id)
            val earlier = mutableJobs.value[owner]
            val kept = (earlier?.failedPosts.orEmpty() - unique.mapTo(mutableSetOf(), Post::id)).toList().takeLast(keptFailures).toSet()
            requests[owner] = requests[owner].orEmpty().filter { it.id in kept } + unique
            update(owner, OfflineMediaJob(kept.size + unique.size, failedPosts = kept, rateLimited = kept.isNotEmpty() && earlier?.rateLimited == true))
            val previous = active[owner]
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val self = currentCoroutineContext().job
                previous?.join()
                val result = com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation {
                    dropUnwanted(owner, self)
                    checkpoint()
                    awaitSources()
                    download(owner, self)
                }
                if (result.isFailure) report(owner, self) {
                    val ids = requests[owner].orEmpty().mapTo(mutableSetOf(), Post::id)
                    OfflineMediaJob(ids.size, failedPosts = ids, isRunning = false, failureReason = "The offline queue could not be saved. Please retry.")
                }
            }
            active[owner] = job
            if (start) job.start()
            return job
        }
    }

    private suspend fun dropUnwanted(owner: String, self: Job) {
        val ids = synchronized(lock) { requests[owner].orEmpty().map(Post::id) }
        val unwanted = ids - stillWanted(owner, ids)
        if (unwanted.isNotEmpty()) report(owner, self) { job ->
            val wanted = requests[owner].orEmpty().filterNot { it.id in unwanted }
            requests[owner] = wanted
            job.copy(totalPosts = wanted.size, failedPosts = job.failedPosts - unwanted)
        }
    }

    private fun appendToRunningJob(owner: String, posts: List<Post>) {
        val job = mutableJobs.value[owner] ?: return
        val merged = (requests[owner].orEmpty() + posts).distinctBy(Post::id)
        val failed = job.failedPosts - posts.mapTo(mutableSetOf(), Post::id)
        if (merged.size == job.totalPosts && failed.size == job.failedPosts.size) return
        if (owner == AUTOMATIC_OFFLINE_OWNER) check(merged.size <= MAX_AUTOMATIC_OFFLINE_POSTS) { "The offline save queue is full" }
        requests[owner] = merged
        update(owner, job.copy(totalPosts = merged.size, failedPosts = failed))
        checkpointInBackground(owner)
    }

    fun retry(owner: String) {
        val posts = synchronized(lock) { requests[owner] }
        if (posts != null) makeAvailableOffline(owner, posts)
        else scope.launch { recoverPendingJobs() }
    }

    fun cancel(owner: String) {
        synchronized(lock) {
            preparations[owner]?.cancel()
            active[owner]?.cancel()
            mutableJobs.value[owner]?.let { update(owner, it.copy(isRunning = false, isCancelled = true)) }
        }
        checkpointInBackground(owner)
    }

    private fun checkpointInBackground(owner: String) {
        scope.launch {
            val result = com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation { checkpoint() }
            if (result.isFailure) mutableJobs.update { jobs ->
                jobs[owner]?.let { job -> jobs + (owner to job.copy(failureReason = "The offline queue update could not be saved.")) } ?: jobs
            }
        }
    }

    suspend fun remove(owner: String) {
        synchronized(lock) { removing[owner] = (removing[owner] ?: 0) + 1 }
        try {
            synchronized(lock) { preparations[owner] }?.cancelAndJoin()
            synchronized(lock) { active[owner] }?.cancelAndJoin()
            mutableJobs.update { jobs -> jobs[owner]?.let { jobs + (owner to it.copy(isRunning = false, isCancelled = true)) } ?: jobs }
            checkpoint()
            store.removeOwner(owner)
            mutableJobs.update { it - owner }
            synchronized(lock) { requests.remove(owner); active.remove(owner) }
        } finally {
            synchronized(lock) { removing.computeIfPresent(owner) { _, count -> (count - 1).takeIf { it > 0 } } }
        }
    }

    suspend fun clear() {
        synchronized(lock) { clearing++ }
        try {
            val running = synchronized(lock) { preparations.values + active.values }
            running.forEach { it.cancel() }
            running.forEach { it.join() }
            mutableJobs.update { jobs -> jobs.mapValues { (_, job) -> job.copy(isRunning = false, isCancelled = true) } }
            checkpoint()
            store.clear()
            mutableJobs.value = emptyMap()
            synchronized(lock) { requests.clear(); active.clear() }
        } finally {
            synchronized(lock) { clearing-- }
        }
    }

    suspend fun find(id: PostId): Post? = store.find(id)

    fun withoutOfflineLocations(post: Post): Post = store.withoutOfflineLocations(post)

    fun saveOnCollectionSave(post: Post) { enqueueOffline(AUTOMATIC_OFFLINE_OWNER, listOf(post), start = true, keptFailures = MAX_AUTOMATIC_KEPT_FAILURES) }

    private suspend fun savePost(post: Post, owner: String): Post {
        val admission = store.admit(owner)
        return postLocks[(post.id.hashCode() and Int.MAX_VALUE) % postLocks.size].withLock {
            store.retain(post.id, owner, admission) ?: slots.withPermit {
                withTimeoutOrNull(postTimeoutMs) {
                    val resolved = resolve(post)
                    check(resolved.id == post.id) { "The provider returned a different post" }
                    val media = selectMedia(resolved)
                    store.save(resolved, media, owner, admission) { ref, output ->
                        acquire(resolved, ref, output)
                        null
                    }
                } ?: throw java.io.IOException("Offline download timed out")
            }
        }
    }

    private suspend fun download(owner: String, self: Job) {
        val completed = mutableSetOf<PostId>()
        try {
            while (true) {
                self.ensureActive()
                val post = nextPost(owner, self, completed) ?: return
                val failure = runCatchingExceptionsPreservingCancellation { savePost(post, owner) }.exceptionOrNull()
                if (failure == null) completed += post.id
                report(owner, self) { job ->
                    if (failure == null) job.copy(completedPosts = completed.size)
                    else job.copy(failedPosts = job.failedPosts + post.id, rateLimited = job.rateLimited || failure.isRateLimitHold)
                }
                checkpoint()
            }
        } finally {
            if (!self.isActive) report(owner, self) { it.copy(isRunning = false, isCancelled = true) }
            com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation { checkpoint() }
        }
    }

    private fun nextPost(owner: String, self: Job, completed: Set<PostId>): Post? = synchronized(lock) {
        val failed = mutableJobs.value[owner]?.failedPosts.orEmpty()
        val posts = requests[owner].orEmpty()
        posts.firstOrNull { it.id !in completed && it.id !in failed }.also { next ->
            if (next == null) report(owner, self) { it.copy(isRunning = false) }
            if (posts.isEmpty()) mutableJobs.update { it - owner }
        }
    }

    private fun report(owner: String, self: Job, change: (OfflineMediaJob) -> OfflineMediaJob) = synchronized(lock) {
        val job = mutableJobs.value[owner]
        if (job == null || active[owner] !== self) return@synchronized
        val changed = change(job)
        update(owner, changed)
        if (!changed.isRunning) active.remove(owner)
    }

    private fun update(owner: String, job: OfflineMediaJob) { mutableJobs.update { it + (owner to job) } }
}

data class OfflineMediaJob(
    val totalPosts: Int,
    val completedPosts: Int = 0,
    val failedPosts: Set<PostId> = emptySet(),
    val isRunning: Boolean = true,
    val isCancelled: Boolean = false,
    val failureReason: String? = null,
    val rateLimited: Boolean = false,
) {
    val failureMessage: String? get() = failureReason ?: when {
        failedPosts.isEmpty() -> null
        rateLimited -> "Some posts could not be saved because a site is limiting requests. Retry later."
        else -> "Some posts could not be saved. Check your connection and download preferences, then retry."
    }
}

class OfflineAwareCacheRepository(
    private val delegate: CacheRepository,
    private val offline: OfflineMediaCoordinator,
) : CacheRepository by delegate {
    override suspend fun cacheFull(post: Post) = offline.saveOnCollectionSave(post)
}

const val AUTOMATIC_OFFLINE_OWNER = "saved-posts"
private const val MAX_AUTOMATIC_OFFLINE_POSTS = 2_000
private const val MAX_AUTOMATIC_KEPT_FAILURES = 1_000
private const val OFFLINE_POST_TIMEOUT_MS = 10 * 60_000L
