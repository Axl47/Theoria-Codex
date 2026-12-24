package com.theoriacodex.data.repository

import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class CheckLanes(val perSource: Int, val overall: Int? = null)

class CreatorChecks(
    private val repository: CreatorFollowsRepository,
    private val registry: SourceAdapterRegistry,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(
        at: Long,
        due: (FollowedCreator) -> Boolean,
        lanes: CheckLanes,
        onError: (FollowedCreator, String) -> Unit = { _, _ -> },
    ) {
        val follows = repository.observe().first().filter(due).sortedBy { listOfNotNull(it.marks.checkedAtEpochMs, it.attemptedAtEpochMs).maxOrNull() ?: Long.MIN_VALUE }
        val overall = lanes.overall?.let { Semaphore(it) }
        val perSource = HashMap<SourceKey, Semaphore>()
        val pending = LinkedHashMap<String, CheckResult?>()
        val lock = Mutex()
        suspend fun flush() {
            val batch = lock.withLock { pending.toMap().also { pending.clear() } }
            withContext(NonCancellable) { repository.recordChecks(batch, at) }
        }
        try {
            coroutineScope {
                follows.forEach { listed ->
                    val lane = perSource.getOrPut(listed.creator.source) { Semaphore(lanes.perSource) }
                    launch {
                        withOptionalPermit(overall) {
                            lane.withPermit {
                                repository.claimCheck(listed.membershipId, at, due)?.let { follow ->
                                    val result = fetch(follow, onError)?.let { CheckResult(it, clock()) }
                                    val full = lock.withLock { pending[follow.membershipId] = result; pending.size >= WRITE_BATCH_SIZE }
                                    if (full) flush()
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            flush()
        }
    }

    private suspend fun fetch(follow: FollowedCreator, onError: (FollowedCreator, String) -> Unit): List<Post>? =
        runCatchingExceptionsPreservingCancellation {
            val adapter = (registry.adapterFor(follow.creator.source) as? CreatorPostsSourceAdapter)
                ?.takeIf { it.supportsCreator(follow.creator) }
                ?: error("Source unavailable; check source accounts")
            withTimeoutOrNull(CHECK_TIMEOUT_MS) { adapter.searchCreatorPosts(follow.creator, null) }?.items
                ?: error("Source timed out; check again")
        }.getOrElse { error ->
            onError(follow, error.message ?: "Could not check creator")
            null
        }

    private suspend fun withOptionalPermit(semaphore: Semaphore?, block: suspend () -> Unit) =
        if (semaphore == null) block() else semaphore.withPermit { block() }

    private companion object {
        const val WRITE_BATCH_SIZE = 25
        const val CHECK_TIMEOUT_MS = 15_000L
    }
}
