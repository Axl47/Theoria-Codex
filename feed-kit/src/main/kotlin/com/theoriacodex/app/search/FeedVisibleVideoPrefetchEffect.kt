package com.theoriacodex.app.search

import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.ui.LocalTabShown
import com.theoriacodex.app.ui.components.LocalFeedMotion
import com.theoriacodex.app.ui.components.LocalFeedViewport
import com.theoriacodex.app.ui.components.rememberLifecycleStarted
import com.theoriacodex.app.viewer.FIRST_SCREEN_PREFETCH_CARDS
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.feedPreviewPlayback
import com.theoriacodex.app.viewer.videoPlaybackInfrastructureOrNull
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun rememberFeedVisibleVideoPrefetch(entries: List<Post?>, gridState: LazyStaggeredGridState): () -> Unit {
    val context = LocalContext.current
    val infrastructure = remember(context) { context.videoPlaybackInfrastructureOrNull() } ?: return {}
    val window = remember(infrastructure) { infrastructure.feedWindow() }
    val shown = feedShown()
    SideEffect { if (shown) window.show() else window.hide() }
    DisposableEffect(window) {
        onDispose { android.os.Handler(android.os.Looper.getMainLooper()).post { window.hide() } }
    }
    val ahead = remember { MutableStateFlow(emptyList<Post>()) }
    FeedLookaheadWindows(entries, gridState, shown) { previews ->
        window.adjacent(previews?.mapNotNull { preview -> preview.feedPreviewPlayback(metered = false) })
        ahead.value = previews.orEmpty()
    }
    FeedAnimationLookaheadEffect(ahead, infrastructure.feedLoaded, infrastructure::isRateLimited)
    return rememberFeedVisibleVideoRequests(entries, gridState, shown, window::visible)
}

@Composable
internal fun feedShown(): Boolean {
    val started by LocalFeedViewport.current?.lifecycleStarted ?: rememberLifecycleStarted()
    return started && LocalTabShown.current()
}

@Composable
internal fun rememberFeedVisibleVideoRequests(
    entries: List<Post?>,
    gridState: LazyStaggeredGridState,
    shown: Boolean = feedShown(),
    onRequests: (List<VideoPlaybackRequest>?) -> Unit,
): () -> Unit {
    val currentEntries by rememberUpdatedState(entries)
    val publish by rememberUpdatedState(onRequests)
    val watch = LocalPostWatchPresentation.current
    val active by rememberUpdatedState(shown)
    val currentMotion by rememberUpdatedState(LocalFeedMotion.current)
    val currentTransition by rememberUpdatedState(LocalViewerReturnTransition.current)
    val dataSaverHolds = LocalFeedViewport.current?.dataSaverHolds
    val controller = remember(gridState) { VisibleVideoPrefetchController { requests -> publish(requests) } }
    val captureView: () -> FeedVisibleVideoView = {
        val eligible = active &&
            currentMotion?.moving == false &&
            currentTransition?.mediaSettling != true
        val visible = if (eligible) gridState.layoutInfo.visibleItemsInfo else emptyList()
        FeedVisibleVideoView(
            eligible = eligible,
            indices = visible.map { it.index },
            entries = currentEntries,
            watch = watch.value,
            skipped = dataSaverHolds?.toList().orEmpty(),
        )
    }
    val currentCapture by rememberUpdatedState(captureView)
    LaunchedEffect(gridState) {
        snapshotFlow { currentCapture() }
            .distinctUntilChanged(FeedVisibleVideoView::sameView)
            .collect(controller::update)
    }
    return remember(controller) { { controller.update(currentCapture()) } }
}

fun feedVisibleVideoRequests(
    visibleIndices: List<Int>,
    entries: List<Post?>,
    watch: PostWatchPresentation,
    limit: Int = FIRST_SCREEN_PREFETCH_CARDS,
    skipped: List<VideoPlaybackRequest> = emptyList(),
): List<VideoPlaybackRequest> {
    val seen = HashSet<Pair<String, Map<String, String>>>()
    val result = ArrayList<VideoPlaybackRequest>(minOf(limit, visibleIndices.size))
    for (index in visibleIndices) {
        if (result.size >= limit) break
        val post = entries.getOrNull(index) ?: continue
        val request = feedCardVideoRequest(post, watch, metered = false) ?: continue
        if (request in skipped) continue
        if (seen.add(request.location to request.headers)) result += request
    }
    return result
}

@Stable
private class VisibleVideoPrefetchController(
    private val publish: (List<VideoPlaybackRequest>?) -> Unit,
) {
    private var lastView: FeedVisibleVideoView? = null
    private var lastEmission: VisibleVideoEmission? = null

    fun update(view: FeedVisibleVideoView) {
        if (lastView?.sameView(view) == true) return
        lastView = view
        val emission = view.emission() ?: return
        if (emission == lastEmission) return
        lastEmission = emission
        publish(emission.requests)
    }
}

private data class VisibleVideoEmission(val requests: List<VideoPlaybackRequest>?)

private data class FeedVisibleVideoView(
    val eligible: Boolean,
    val indices: List<Int>,
    val entries: List<Post?>,
    val watch: PostWatchPresentation,
    val skipped: List<VideoPlaybackRequest>,
) {
    fun sameView(other: FeedVisibleVideoView): Boolean = if (!eligible || !other.eligible) {
        eligible == other.eligible
    } else {
        indices == other.indices && entries === other.entries && watch === other.watch && skipped == other.skipped
    }

    fun emission(): VisibleVideoEmission? {
        if (!eligible || entries.isEmpty()) return VisibleVideoEmission(null)
        if (indices.isEmpty()) return null
        if (indices.none { entries.getOrNull(it) != null }) return VisibleVideoEmission(null)
        return VisibleVideoEmission(feedVisibleVideoRequests(indices, entries, watch, skipped = skipped))
    }
}
