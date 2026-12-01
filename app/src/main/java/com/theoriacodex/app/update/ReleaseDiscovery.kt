package com.theoriacodex.app.update

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class ReleaseFeedPhase { Unloaded, Checking, Cached, Unavailable }

data class ReleaseFeedState(
    val releases: List<RemoteUpdate>? = null,
    val phase: ReleaseFeedPhase = ReleaseFeedPhase.Unloaded,
)

class UpdateCheckHeldException(val retryNotBeforeEpochMs: Long) :
    IOException("GitHub asked the updater to wait before checking again")

internal object DiscoveryPolicy {
    const val BUDGET_MS: Long = 15_000L
    const val SUCCESS_COOLDOWN_MS: Long = 6L * 60L * 60L * 1000L
    const val FAILURE_COOLDOWN_MS: Long = 15L * 60L * 1000L
    const val MIN_THROTTLE_HOLD_MS: Long = 60L * 60L * 1000L
    const val MAX_THROTTLE_HOLD_MS: Long = 24L * 60L * 60L * 1000L
    const val MANUAL_DEBOUNCE_MS: Long = 60_000L
    private const val MS_PER_SECOND = 1_000L

    fun automaticDue(snapshot: UpdateStateSnapshot, now: Long): Boolean =
        !held(snapshot, now) && !waiting(snapshot.nextAutomaticCheckAtEpochMs, now, SUCCESS_COOLDOWN_MS)

    fun held(snapshot: UpdateStateSnapshot, now: Long): Boolean =
        waiting(snapshot.retryNotBeforeEpochMs, now, MAX_THROTTLE_HOLD_MS)

    fun debounced(lastManualAtMs: Long, now: Long): Boolean = now - lastManualAtMs in 0 until MANUAL_DEBOUNCE_MS

    fun throttleHold(now: Long, throttle: ReleaseFeedResponse.Throttled): Long {
        val retryAfter = throttle.retryAfterSeconds
            ?.coerceIn(0L, MAX_THROTTLE_HOLD_MS / MS_PER_SECOND)
            ?.let { now + it * MS_PER_SECOND }
        val reset = throttle.resetEpochSeconds?.coerceIn(0L, Long.MAX_VALUE / MS_PER_SECOND)?.times(MS_PER_SECOND)
        return maxOf(now + MIN_THROTTLE_HOLD_MS, retryAfter ?: 0L, reset ?: 0L).coerceAtMost(now + MAX_THROTTLE_HOLD_MS)
    }

    fun afterDiscovery(
        current: UpdateStateSnapshot,
        response: Result<ReleaseFeedResponse>,
        now: Long,
    ): UpdateStateSnapshot = when (val answer = response.getOrNull()) {
        null -> current.copy(nextAutomaticCheckAtEpochMs = now + FAILURE_COOLDOWN_MS)
        is ReleaseFeedResponse.Releases -> current.copy(
            releaseFeedCache = ReleaseFeedCache(entries = answer.releases, etag = answer.etag),
            nextAutomaticCheckAtEpochMs = now + SUCCESS_COOLDOWN_MS,
            retryNotBeforeEpochMs = null,
        )
        ReleaseFeedResponse.NotModified -> current.copy(
            nextAutomaticCheckAtEpochMs = now + SUCCESS_COOLDOWN_MS,
            retryNotBeforeEpochMs = null,
        )
        is ReleaseFeedResponse.Throttled -> current.copy(retryNotBeforeEpochMs = throttleHold(now, answer))
    }

    private fun waiting(deadline: Long?, now: Long, window: Long): Boolean =
        deadline != null && deadline > now && deadline - now <= window
}

internal class ReleaseDiscovery(
    private val feedClient: UpdateFeedClient,
    private val stateStore: UpdateStateStore,
    private val scope: CoroutineScope,
    private val nowProvider: () -> Long,
    private val beforePublish: (List<RemoteUpdate>?) -> Unit = {},
) {
    private val admission = Mutex()
    private var inFlight: Deferred<Result<Unit>>? = null
    private var lastManual: Pair<Long, Deferred<Result<Unit>>>? = null
    private val mutableState = MutableStateFlow(ReleaseFeedState())
    val state: StateFlow<ReleaseFeedState> = mutableState.asStateFlow()
    val releases: List<RemoteUpdate>? get() = mutableState.value.releases

    fun publish(snapshot: UpdateStateSnapshot) {
        mutableState.value = ReleaseFeedState(snapshot.releaseFeedCache?.entries, ReleaseFeedPhase.Cached)
    }

    suspend fun refreshIfDue(): Result<Unit>? {
        val request = admission.withLock {
            inFlight?.takeIf { it.isActive }
                ?: stateStore.snapshot().takeIf { DiscoveryPolicy.automaticDue(it, nowProvider()) }?.let(::start)
        }
        return request?.await()
    }

    suspend fun refreshNow(): Result<Unit> {
        val request = admission.withLock {
            val now = nowProvider()
            inFlight?.takeIf { it.isActive }?.also { lastManual = now to it } ?: run {
                val snapshot = stateStore.snapshot()
                val hold = snapshot.retryNotBeforeEpochMs
                if (hold != null && DiscoveryPolicy.held(snapshot, now)) return Result.failure(UpdateCheckHeldException(hold))
                lastManual?.takeIf { (at, _) -> DiscoveryPolicy.debounced(at, now) }?.second
                    ?: start(snapshot).also { lastManual = now to it }
            }
        }
        return request.await()
    }

    private fun start(snapshot: UpdateStateSnapshot): Deferred<Result<Unit>> {
        mutableState.update { it.copy(phase = ReleaseFeedPhase.Checking) }
        return scope.async { discover(snapshot.releaseFeedCache) }.also { inFlight = it }
    }

    private suspend fun discover(cache: ReleaseFeedCache?): Result<Unit> {
        val response = runCatchingPreservingCancellation {
            withTimeoutOrNull(DiscoveryPolicy.BUDGET_MS) { fetch(cache) } ?: throw IOException("Update check timed out")
        }
        val now = nowProvider()
        var committed: UpdateStateSnapshot? = null
        val write = runCatchingPreservingCancellation {
            stateStore.update { current -> DiscoveryPolicy.afterDiscovery(current, response, now).also { committed = it } }
        }
        val saved = committed.takeIf { write.isSuccess }
        if (saved != null) {
            runCatchingPreservingCancellation { beforePublish(saved.releaseFeedCache?.entries) }
        }
        val failure = response.exceptionOrNull() ?: write.exceptionOrNull()
            ?: saved?.retryNotBeforeEpochMs
                ?.takeIf { response.getOrNull() is ReleaseFeedResponse.Throttled }
                ?.let(::UpdateCheckHeldException)
        mutableState.value = ReleaseFeedState(
            releases = saved?.releaseFeedCache?.entries ?: releases,
            phase = if (failure == null) ReleaseFeedPhase.Cached else ReleaseFeedPhase.Unavailable,
        )
        return failure?.let { Result.failure(it) } ?: Result.success(Unit)
    }

    private suspend fun fetch(cache: ReleaseFeedCache?): ReleaseFeedResponse {
        val response = feedClient.fetchReleases(cache?.etag)
        if (response != ReleaseFeedResponse.NotModified || cache != null) return response
        val retried = feedClient.fetchReleases(etag = null)
        if (retried == ReleaseFeedResponse.NotModified) throw IOException("GitHub answered 304 without a cached release list")
        return retried
    }
}
