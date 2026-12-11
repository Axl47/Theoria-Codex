package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.search.FEED_PLAYER_ACTIVATION_DELAY_MS
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

const val FEED_VIDEO_LOOKAHEAD_CARDS = 4
internal const val FEED_VIDEO_PREFETCH_BYTES = 1L * 1024L * 1024L
internal const val FEED_VIDEO_LOOKAHEAD_SETTLE_MS = FEED_PLAYER_ACTIVATION_DELAY_MS + 120L

class FeedVideoLookahead internal constructor(
    scope: CoroutineScope,
    private val admission: MediaAdmission,
    private val players: Flow<FeedLoad>,
    private val metered: () -> Boolean,
    private val prefetch: suspend (VideoPlaybackRequest) -> Unit,
    private val warm: suspend (VideoPlaybackRequest) -> Unit,
) {
    private val lock = Any()
    private val role = MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)
    private val windows = LinkedHashMap<Any, List<VideoPlaybackRequest>>()
    private val window = MutableStateFlow(emptyList<VideoPlaybackRequest>())
    private val done = HashSet<VideoPlaybackRequest>()
    private var running: Fetch? = null

    init {
        scope.launch {
            combine(window, players, admission.demand) { requests, load, demand ->
                if (load != FeedLoad.BUFFERING && (demand == null || demand <= role.value)) requests else emptyList()
            }
                .distinctUntilChanged()
                .collectLatest { requests -> if (requests.isNotEmpty()) drain(requests) }
        }
    }

    fun update(owner: Any, requests: List<VideoPlaybackRequest>) = synchronized(lock) {
        windows.remove(owner)
        windows[owner] = requests
        publish()
    }

    fun stop(owner: Any) = synchronized(lock) {
        windows.remove(owner)
        publish()
    }

    fun stop() = synchronized(lock) {
        windows.clear()
        publish()
    }

    internal fun handOver(cacheKey: String): Job? = synchronized(lock) {
        running?.takeIf { it.cacheKey == cacheKey }?.job?.apply { cancel() }
    }

    private fun publish() {
        val requests = windows.values.lastOrNull().orEmpty().filter { isHttpVideoLocation(it.location) }
        done.retainAll(requests.toSet())
        window.value = requests
    }

    private suspend fun drain(requests: List<VideoPlaybackRequest>) = coroutineScope {
        do {
            players.first { it == FeedLoad.IDLE }
        } while (withTimeoutOrNull(FEED_VIDEO_LOOKAHEAD_SETTLE_MS) { players.first { it != FeedLoad.IDLE } } != null)
        while (!metered()) {
            val request = synchronized(lock) { requests.firstOrNull { it !in done } } ?: break
            val job = launch(start = CoroutineStart.LAZY) { fetch(request) }
            val cacheKey = if (request.usesSharedCache()) videoCacheKey(request.location, request.headers) else null
            synchronized(lock) { running = Fetch(cacheKey, job) }
            job.invokeOnCompletion { synchronized(lock) { if (running?.job === job) running = null } }
            job.join()
            synchronized(lock) { done += request }
            players.first { it == FeedLoad.IDLE }
        }
    }

    private suspend fun fetch(request: VideoPlaybackRequest) {
        runCatchingPreservingCancellation {
            admission.admitted(role) {
                when {
                    metered() -> Unit
                    request.usesSharedCache() -> prefetch(request)
                    else -> warm(request)
                }
            }
        }
    }

    private class Fetch(val cacheKey: String?, val job: Job)
}
