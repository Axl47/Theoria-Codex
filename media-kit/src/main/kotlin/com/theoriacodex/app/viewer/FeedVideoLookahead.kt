package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val FEED_VIDEO_LOOKAHEAD_CARDS = 4
internal const val FEED_VIDEO_PREFETCH_BYTES = 1L * 1024L * 1024L
internal const val FEED_VIDEO_LOOKAHEAD_SETTLE_MS = 150L

class FeedVideoLookahead internal constructor(
    private val scope: CoroutineScope,
    private val admission: MediaAdmission,
    private val metered: () -> Boolean,
    private val prefetch: suspend (VideoPlaybackRequest) -> Unit,
    private val warm: suspend (VideoPlaybackRequest) -> Unit,
) {
    private val lock = Any()
    private val role = MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)
    private val oneAtATime = Mutex()
    private val windows = LinkedHashMap<Any, List<VideoPlaybackRequest>>()
    private val wanted = LinkedHashMap<VideoPlaybackRequest, Job>()
    private var current = emptySet<VideoPlaybackRequest>()
    private var settling: Job? = null

    fun update(owner: Any, window: List<VideoPlaybackRequest>) = synchronized(lock) {
        windows.remove(owner)
        windows[owner] = window
        follow(window)
    }

    fun stop(owner: Any) = synchronized(lock) {
        val leading = windows.keys.lastOrNull()
        windows.remove(owner)
        if (owner == leading) follow(windows.values.lastOrNull().orEmpty())
    }

    fun stop() = synchronized(lock) {
        windows.clear()
        follow(emptyList())
    }

    internal fun handOver(request: VideoPlaybackRequest): Job? = synchronized(lock) {
        current = current - request
        wanted.remove(request)?.apply { cancel() }
    }

    private fun follow(window: List<VideoPlaybackRequest>) {
        settling?.cancel()
        current = window.filterTo(LinkedHashSet()) { it.usesSharedCache() || isHttpVideoLocation(it.location) }
        admission.batch {
            val entries = wanted.entries.iterator()
            while (entries.hasNext()) {
                val (request, job) = entries.next()
                if (request !in current) {
                    job.cancel()
                    entries.remove()
                }
            }
        }
        val fresh = current.filterNot(wanted::containsKey)
        settling = if (fresh.isEmpty()) {
            null
        } else {
            scope.launch {
                delay(FEED_VIDEO_LOOKAHEAD_SETTLE_MS)
                start(fresh)
            }
        }
    }

    private fun start(fresh: List<VideoPlaybackRequest>) = synchronized(lock) {
        fresh.filter { it in current && it !in wanted }.forEach { request ->
            wanted[request] = scope.launch(start = CoroutineStart.UNDISPATCHED) { fetch(request) }
        }
    }

    private suspend fun fetch(request: VideoPlaybackRequest) {
        runCatchingPreservingCancellation {
            oneAtATime.withLock {
                admission.admitted(role) {
                    when {
                        metered() -> Unit
                        request.usesSharedCache() -> prefetch(request)
                        else -> warm(request)
                    }
                }
            }
        }
    }
}
