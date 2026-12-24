package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.search.FEED_PLAYER_ACTIVATION_DELAY_MS
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

const val FEED_VIDEO_LOOKAHEAD_CARDS = 4
internal const val FEED_VIDEO_PREFETCH_BYTES = 1L * 1024L * 1024L
internal const val FEED_VIDEO_WARM_CARDS = 2
const val FEED_VIDEO_LOOKAHEAD_SETTLE_MS = FEED_PLAYER_ACTIVATION_DELAY_MS + 120L

internal fun feedLoaded(playersIdle: Flow<Boolean>, admission: MediaAdmission): Flow<Boolean> =
    combine(playersIdle, admission.demand) { idle, demand -> idle && (demand == null || demand == AdmissionRole.DISTANT_PREFETCH) }
        .distinctUntilChanged()

internal class FeedVideoLookahead(
    transfers: VideoTransfers,
    admission: MediaAdmission,
    playersIdle: Flow<Boolean>,
) {
    init {
        val role = MutableStateFlow(AdmissionRole.DISTANT_PREFETCH)
        transfers.scope.launch {
            val done = mutableSetOf<String>()
            val warmed: MutableSet<String> = ConcurrentHashMap.newKeySet()
            combine(transfers.window, feedLoaded(playersIdle, admission), ::Pair).distinctUntilChanged().collectLatest { (window, allowed) ->
                val requests = window.requests
                val keys = requests.map { it.transferKey }.toSet()
                done.retainAll(keys)
                warmed.retainAll(keys)
                if (!window.enabled || requests.isEmpty()) return@collectLatest
                delay(FEED_VIDEO_LOOKAHEAD_SETTLE_MS)
                if (!allowed) {
                    window.nextRow
                        .filter { it.transferKey !in done && warmed.add(it.transferKey) }
                        .forEach { request ->
                            transfers.scope.launch {
                                if (!transfers.warmNextRow(request)) warmed.remove(request.transferKey)
                            }
                        }
                    return@collectLatest
                }
                for (request in requests) {
                    if (transfers.window.value !== window) return@collectLatest
                    val key = request.transferKey
                    if (key in done || !isHttpVideoLocation(request.location)) continue
                    if (key in warmed && !request.usesSharedCache()) continue
                    val result = runCatchingPreservingCancellation {
                        admission.admitted(role) { transfers.lookAhead(request) }
                    }
                    if (result.getOrDefault(false)) done += key
                }
            }
        }
    }
}
