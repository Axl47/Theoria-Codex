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

const val FEED_VIDEO_LOOKAHEAD_CARDS = 4
internal const val FEED_VIDEO_PREFETCH_BYTES = 1L * 1024L * 1024L
internal const val FEED_VIDEO_LOOKAHEAD_SETTLE_MS = 150L

class FeedVideoLookahead internal constructor(
    private val scope: CoroutineScope,
    private val admission: MediaAdmission,
    private val metered: () -> Boolean,
    private val prefetch: suspend (VideoPlaybackRequest) -> Unit,
    private val warm: (VideoPlaybackRequest) -> Unit,
) {
    private val lock = Any()
    private val role = MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)
    private val wanted = LinkedHashMap<VideoPlaybackRequest, Job>()
    private var current = emptySet<VideoPlaybackRequest>()
    private var settling: Job? = null

    fun update(window: List<VideoPlaybackRequest>) = synchronized(lock) {
        settling?.cancel()
        current = window.toSet()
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
        val fresh = window.distinct().filterNot(wanted::containsKey)
        settling = if (fresh.isEmpty()) {
            null
        } else {
            scope.launch {
                delay(FEED_VIDEO_LOOKAHEAD_SETTLE_MS)
                start(fresh)
            }
        }
    }

    fun stop() = update(emptyList())

    private fun start(fresh: List<VideoPlaybackRequest>) = synchronized(lock) {
        if (metered()) return@synchronized
        admission.batch {
            fresh.filter { it in current && it !in wanted }.forEach { request ->
                wanted[request] = scope.launch(start = CoroutineStart.UNDISPATCHED) { fetch(request) }
            }
        }
    }

    private suspend fun fetch(request: VideoPlaybackRequest) {
        when {
            request.usesSharedCache() -> runCatchingPreservingCancellation { admission.admitted(role) { prefetch(request) } }
            isHttpVideoLocation(request.location) -> warm(request)
        }
    }
}
