package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.search.FEED_PLAYER_ACTIVATION_DELAY_MS
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

const val FEED_VIDEO_LOOKAHEAD_CARDS = 4
internal const val FEED_VIDEO_PREFETCH_BYTES = 1L * 1024L * 1024L
internal const val FEED_VIDEO_LOOKAHEAD_SETTLE_MS = FEED_PLAYER_ACTIVATION_DELAY_MS + 120L

class FeedVideoLookahead internal constructor(
    scope: CoroutineScope,
    private val admission: MediaAdmission,
    playersIdle: Flow<Boolean>,
    metered: Flow<Boolean>,
    private val prefetch: suspend (VideoPlaybackRequest) -> Unit,
    private val warm: suspend (VideoPlaybackRequest) -> Unit,
) {
    private val lock = Any()
    private val role = MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)
    private val windows = LinkedHashMap<Any, List<VideoPlaybackRequest>>()
    private val window = MutableStateFlow(emptyList<VideoPlaybackRequest>())
    private val done = HashSet<VideoPlaybackRequest>()
    private var running: Fetch? = null
    private val open = combine(playersIdle, metered, admission.demand) { idle, onMetered, demand ->
        idle && !onMetered && (demand == null || demand <= role.value)
    }.distinctUntilChanged()

    init {
        scope.launch {
            combine(window, open) { requests, open -> if (open) requests else emptyList() }
                .distinctUntilChanged()
                .collectLatest { requests -> if (requests.isNotEmpty()) drain(requests) }
        }
    }

    fun update(owner: Any, requests: List<VideoPlaybackRequest>) {
        synchronized(lock) {
            windows.remove(owner)
            windows[owner] = requests
            publish()
        }?.cancel()
    }

    fun stop(owner: Any) {
        synchronized(lock) {
            windows.remove(owner)
            publish()
        }?.cancel()
    }

    fun stop() {
        synchronized(lock) {
            windows.clear()
            publish()
        }?.cancel()
    }

    internal fun handOver(cacheKey: String): Job? = synchronized(lock) {
        running?.takeIf { it.cacheKey == cacheKey }?.also { if (it.request in window.value) done += it.request }?.job
    }?.apply { cancel() }

    private fun publish(): Job? {
        val requests = windows.values.lastOrNull().orEmpty().filter { isHttpVideoLocation(it.location) }
        done.retainAll(requests.toSet())
        window.value = requests
        return running?.takeIf { it.request !in requests }?.job
    }

    private suspend fun drain(requests: List<VideoPlaybackRequest>) = coroutineScope {
        delay(FEED_VIDEO_LOOKAHEAD_SETTLE_MS)
        while (true) {
            open.first { it }
            val fetch = synchronized(lock) { next(requests) } ?: break
            fetch.job.invokeOnCompletion { synchronized(lock) { if (running === fetch) running = null } }
            fetch.job.join()
            synchronized(lock) { if (!fetch.job.isCancelled && fetch.request in window.value) done += fetch.request }
        }
    }

    private fun CoroutineScope.next(requests: List<VideoPlaybackRequest>): Fetch? {
        val request = requests.firstOrNull { it !in done && it in window.value } ?: return null
        val cacheKey = if (request.usesSharedCache()) videoCacheKey(request.location, request.headers) else null
        return Fetch(request, cacheKey, launch(start = CoroutineStart.LAZY) { fetch(request) }).also { running = it }
    }

    private suspend fun fetch(request: VideoPlaybackRequest) {
        runCatchingPreservingCancellation {
            admission.admitted(role) {
                if (request.usesSharedCache()) prefetch(request) else warm(request)
            }
        }
    }

    private class Fetch(val request: VideoPlaybackRequest, val cacheKey: String?, val job: Job)
}
