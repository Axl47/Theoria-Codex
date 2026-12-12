package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.search.FEED_PLAYER_ACTIVATION_DELAY_MS
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

const val FEED_VIDEO_LOOKAHEAD_CARDS = 4
internal const val FEED_VIDEO_PREFETCH_BYTES = 1L * 1024L * 1024L
internal const val FEED_VIDEO_LOOKAHEAD_SETTLE_MS = FEED_PLAYER_ACTIVATION_DELAY_MS + 120L

internal class FeedVideoLookahead(
    scope: CoroutineScope,
    admission: MediaAdmission,
    playersIdle: Flow<Boolean>,
    permitted: Flow<Boolean>,
    window: Flow<List<VideoPlaybackRequest>>,
    fetch: suspend (VideoPlaybackRequest) -> Boolean,
) {
    init {
        val role = MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)
        val open = combine(playersIdle, permitted, admission.demand) { idle, enabled, demand ->
            idle && enabled && (demand == null || demand <= role.value)
        }
        scope.launch {
            val done = mutableSetOf<String>()
            combine(window, open, ::Pair).distinctUntilChanged().collectLatest { (requests, allowed) ->
                done.retainAll(requests.map { it.transferKey }.toSet())
                if (!allowed || requests.isEmpty()) return@collectLatest
                delay(FEED_VIDEO_LOOKAHEAD_SETTLE_MS)
                for (request in requests) {
                    val key = request.transferKey
                    if (key in done || !isHttpVideoLocation(request.location)) continue
                    val completed = runCatchingPreservingCancellation { admission.admitted(role) { fetch(request) } }
                    if (completed.getOrDefault(false)) done += key
                }
            }
        }
    }
}
