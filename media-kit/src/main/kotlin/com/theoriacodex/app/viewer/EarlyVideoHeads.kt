@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.SystemClock
import android.util.Log
import androidx.media3.datasource.cache.Cache
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val FIRST_SCREEN_PREFETCH_CARDS = 6
internal const val FIRST_SCREEN_HEAD_BYTES = FEED_VIDEO_PREFETCH_BYTES

internal class EarlyVideoHeads(
    private val cache: Cache,
    private val scope: CoroutineScope,
    private val allowSpeculative: () -> Boolean,
    private val meteredChanges: Flow<Boolean>,
    private val fetchHead: suspend (request: VideoPlaybackRequest, maxBytes: Long) -> Boolean,
    private val onHeadCached: suspend (request: VideoPlaybackRequest, cacheKey: String) -> Unit,
    private val warm: suspend (VideoPlaybackRequest) -> Unit,
    private val awaitReusableSlot: suspend (String, Deferred<Unit>) -> Unit = { _, _ -> },
) {
    private val inFlight = ConcurrentHashMap<String, HeadFetch>()
    private val speculativeJobs = ConcurrentHashMap<Job, SpeculativeTag>()
    private val cancelGeneration = AtomicLong(0L)
    private val ownerLock = Any()
    private var activeOwner: Any? = null
    private var activeTargets: Set<String> = emptySet()
    private var feedClaimed = false
    private var meteredObserver: Job? = null

    private data class SpeculativeTag(val owner: Any, val identity: String)

    private data class SelectedRequest(val request: VideoPlaybackRequest, val identity: String)

    internal class HeadFetch(val cacheKey: String, @Volatile var owner: Any) {
        lateinit var job: Job
        @Volatile var fetching = false
        val handedOver = CompletableDeferred<Unit>()
    }

    private fun isDesiredLocked(owner: Any, identity: String): Boolean =
        if (owner === STARTUP_OWNER) !feedClaimed else activeOwner === owner && identity in activeTargets

    private fun isStillDesired(owner: Any, identity: String): Boolean =
        synchronized(ownerLock) { isDesiredLocked(owner, identity) }

    fun start(
        requests: List<VideoPlaybackRequest>,
        maxBytes: Long = FIRST_SCREEN_HEAD_BYTES,
    ) {
        if (requests.isEmpty() || !allowSpeculative()) return
        if (synchronized(ownerLock) { feedClaimed }) return
        val generation = cancelGeneration.get()
        val selected = selectDistinctRequests(requests)
        if (selected.isEmpty()) return
        selected.forEach { item -> startOne(item, maxBytes, generation, STARTUP_OWNER) }
    }

    fun startForFeed(
        owner: Any,
        requests: List<VideoPlaybackRequest>,
        maxBytes: Long = FIRST_SCREEN_HEAD_BYTES,
    ) {
        val selected = selectDistinctRequests(requests)
        if (selected.isEmpty()) {
            stopForFeed(owner)
            return
        }
        val desiredKeys = selected.mapTo(HashSet(selected.size)) { it.identity }
        val headsToCancel = ArrayList<HeadFetch>()
        val jobsToCancel = ArrayList<Job>()
        val previousKeys = synchronized(ownerLock) {
            feedClaimed = true
            val previous = if (activeOwner === owner) activeTargets else emptySet()
            activeOwner = owner
            activeTargets = desiredKeys
            collectStaleForFeedLocked(owner, desiredKeys, headsToCancel, jobsToCancel)
            previous
        }
        headsToCancel.forEach(::cancelUnadoptedHead)
        jobsToCancel.forEach(::cancelSpeculativeJob)
        if (!allowSpeculative()) {
            stopMeteredObserverIfIdle()
            return
        }
        val generation = cancelGeneration.get()
        selected.forEach { item ->
            if (item.request.usesSharedCache()) {
                startOne(item, maxBytes, generation, owner)
            } else if (item.identity !in previousKeys) {
                launchSpeculative(generation, owner, item.identity) { warm(item.request) }
            }
        }
    }

    fun stopForFeed(owner: Any) {
        val headsToCancel = ArrayList<HeadFetch>()
        val jobsToCancel = ArrayList<Job>()
        synchronized(ownerLock) {
            if (activeOwner !== owner) return
            activeOwner = null
            activeTargets = emptySet()
            inFlight.values.forEach { head -> if (head.owner === owner) headsToCancel += head }
            speculativeJobs.forEach { (job, tag) -> if (tag.owner === owner) jobsToCancel += job }
        }
        headsToCancel.forEach(::cancelUnadoptedHead)
        jobsToCancel.forEach(::cancelSpeculativeJob)
        stopMeteredObserverIfIdle()
    }

    private fun cancelUnadoptedHead(head: HeadFetch) {
        if (head.handedOver.isCompleted) return
        head.job.cancel()
        inFlight.remove(head.cacheKey, head)
    }

    private fun cancelSpeculativeJob(job: Job) {
        speculativeJobs.remove(job)
        job.cancel()
    }

    private fun collectStaleForFeedLocked(
        activeOwner: Any,
        desiredKeys: Set<String>,
        headsToCancel: MutableList<HeadFetch>,
        jobsToCancel: MutableList<Job>,
    ) {
        inFlight.forEach { (key, head) ->
            if (key in desiredKeys) {
                head.owner = activeOwner
            } else {
                headsToCancel += head
            }
        }
        speculativeJobs.forEach { (job, tag) ->
            if (tag.identity !in desiredKeys) {
                jobsToCancel += job
            } else {
                speculativeJobs.replace(job, tag, tag.copy(owner = activeOwner))
            }
        }
    }

    private fun selectDistinctRequests(requests: List<VideoPlaybackRequest>): List<SelectedRequest> {
        val seen = HashSet<String>(FIRST_SCREEN_PREFETCH_CARDS)
        val selected = ArrayList<SelectedRequest>(minOf(requests.size, FIRST_SCREEN_PREFETCH_CARDS))
        for (request in requests) {
            if (selected.size >= FIRST_SCREEN_PREFETCH_CARDS) break
            if (request.location.toHttpUrlOrNull() == null) continue
            val identity = requestIdentity(request)
            if (seen.add(identity)) selected += SelectedRequest(request, identity)
        }
        return selected
    }

    private fun requestIdentity(request: VideoPlaybackRequest): String =
        if (request.usesSharedCache()) videoCacheKey(request.location, request.headers) else request.location

    private fun startOne(item: SelectedRequest, maxBytes: Long, generation: Long, owner: Any) {
        val request = item.request
        val key = item.identity
        if (!request.usesSharedCache()) {
            launchSpeculative(generation, owner, key) { warm(request) }
            return
        }
        if (inFlight.containsKey(key)) return
        val head = HeadFetch(key, owner)
        val job = scope.launch(start = CoroutineStart.LAZY) { runHead(key, head, request, maxBytes, generation) }
        head.job = job
        job.invokeOnCompletion {
            inFlight.remove(key, head)
            stopMeteredObserverIfIdle()
        }
        val published = synchronized(ownerLock) {
            if (cancelGeneration.get() != generation || !allowSpeculative() || !isDesiredLocked(owner, key)) {
                false
            } else if (inFlight.putIfAbsent(key, head) != null) {
                false
            } else {
                ensureObservingMeteredLocked()
                true
            }
        }
        if (!published) {
            job.cancel()
            return
        }
        job.start()
    }

    private suspend fun runHead(
        key: String,
        head: HeadFetch,
        request: VideoPlaybackRequest,
        maxBytes: Long,
        generation: Long,
    ) {
        var committed = false
        val startedAt = SystemClock.elapsedRealtime()
        try {
            if (shouldSkipHead(key, maxBytes, generation)) {
                Log.i(EXP_TAG, "head skip key=${key.takeLast(8)} before slot")
                return
            }
            awaitReusableSlot(request.location, head.handedOver)
            if (shouldSkipHead(key, maxBytes, generation)) {
                Log.i(EXP_TAG, "head skip key=${key.takeLast(8)} after slot")
                return
            }
            head.fetching = true
            committed = runCatchingPreservingCancellation { fetchHead(request, maxBytes) }.getOrDefault(false)
            Log.i(EXP_TAG, "head done key=${key.takeLast(8)} committed=$committed ms=${SystemClock.elapsedRealtime() - startedAt}")
        } finally {
            inFlight.remove(key, head)
            stopMeteredObserverIfIdle()
        }
        val currentOwner = head.owner
        if (committed && cancelGeneration.get() == generation && allowSpeculative() && isStillDesired(currentOwner, key)) {
            launchSpeculative(generation, currentOwner, key) { onHeadCached(request, key) }
        }
    }

    private fun shouldSkipHead(
        key: String,
        maxBytes: Long,
        generation: Long,
    ): Boolean = cancelGeneration.get() != generation ||
        !allowSpeculative() ||
        alreadyCachedOrLocked(key, maxBytes)

    private fun launchSpeculative(generation: Long, owner: Any, identity: String, block: suspend () -> Unit) {
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            val currentOwner = speculativeJobs[job]?.owner ?: owner
            if (cancelGeneration.get() == generation && allowSpeculative() && isStillDesired(currentOwner, identity)) {
                runCatchingPreservingCancellation { block() }
            }
        }
        job.invokeOnCompletion {
            speculativeJobs.remove(job)
            stopMeteredObserverIfIdle()
        }
        val published = synchronized(ownerLock) {
            if (cancelGeneration.get() != generation || !allowSpeculative() || !isDesiredLocked(owner, identity)) {
                false
            } else {
                speculativeJobs[job] = SpeculativeTag(owner, identity)
                ensureObservingMeteredLocked()
                true
            }
        }
        if (!published) {
            job.cancel()
            return
        }
        job.start()
    }

    fun handOver(cacheKey: String): Job? {
        val head = inFlight[cacheKey] ?: return null
        val first = head.handedOver.complete(Unit)
        if (!head.fetching) {
            Log.i(EXP_TAG, "handover key=${cacheKey.takeLast(8)} not fetching")
            return null
        }
        if (first) {
            val at = SystemClock.elapsedRealtime()
            Log.i(EXP_TAG, "handover key=${cacheKey.takeLast(8)} waiting")
            head.job.invokeOnCompletion { error ->
                val waited = SystemClock.elapsedRealtime() - at
                Log.i(EXP_TAG, "handover key=${cacheKey.takeLast(8)} completed waitedMs=$waited timedOut=${waited > HAND_OVER_WAIT_MS} cancelled=${error != null}")
            }
        }
        return head.job
    }

    fun isAdopted(cacheKey: String): Boolean = false

    fun activeSpeculativeCount(): Int = inFlight.size + speculativeJobs.size

    fun cancelAll() {
        cancelGeneration.incrementAndGet()
        synchronized(ownerLock) {
            activeOwner = null
            activeTargets = emptySet()
        }
        inFlight.values.forEach(::cancelUnadoptedHead)
        speculativeJobs.keys.forEach(::cancelSpeculativeJob)
        stopMeteredObserverIfIdle()
    }

    private fun alreadyCachedOrLocked(key: String, maxBytes: Long): Boolean {
        if (cache.isFullyCached(key) || cache.getCachedLength(key, 0L, maxBytes) > 0L) return true
        val span = runCatching { cache.startReadWriteNonBlocking(key, 0L, 1L) }.getOrNull() ?: return true
        if (!span.isHoleSpan) return true
        runCatching { cache.releaseHoleSpan(span) }
        return false
    }

    private fun ensureObservingMeteredLocked() {
        if (meteredObserver?.isActive == true) return
        meteredObserver = scope.launch {
            meteredChanges.collect { metered -> if (metered) cancelAll() }
        }
    }

    private fun stopMeteredObserverIfIdle() {
        val toCancel = synchronized(ownerLock) {
            if (inFlight.isEmpty() && speculativeJobs.isEmpty()) {
                meteredObserver.also { meteredObserver = null }
            } else {
                null
            }
        }
        toCancel?.cancel()
    }

    private companion object {
        val STARTUP_OWNER = Any()
        const val EXP_TAG = "ExpColdCache"
    }
}
