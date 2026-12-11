package com.theoriacodex.app.search

import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.media.feedPreviewLocation
import com.theoriacodex.app.media.mediaNetworkMeteredChanges
import com.theoriacodex.app.media.isPixivUgoiraPost
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.ui.LocalTabShown
import com.theoriacodex.app.ui.components.rememberLifecycleStarted
import com.theoriacodex.app.viewer.FEED_VIDEO_LOOKAHEAD_CARDS
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.feedVideoLookahead
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun FeedVideoLookaheadEffect(entries: List<Post?>, gridState: LazyStaggeredGridState) {
    val context = LocalContext.current
    val lookahead = remember(context) { context.feedVideoLookahead() } ?: return
    val owner = remember { Any() }
    val metered = remember(context) { context.mediaNetworkMeteredChanges() }
    DisposableEffect(lookahead) { onDispose { lookahead.stop(owner) } }
    FeedLookaheadWindows(entries, gridState, metered) { window -> if (window == null) lookahead.stop(owner) else lookahead.update(owner, window) }
}

@Composable
internal fun FeedLookaheadWindows(
    entries: List<Post?>,
    gridState: LazyStaggeredGridState,
    metered: Flow<Boolean>,
    onWindow: (List<VideoPlaybackRequest>?) -> Unit,
) {
    val currentEntries by rememberUpdatedState(entries)
    val publish by rememberUpdatedState(onWindow)
    val watch = LocalPostWatchPresentation.current
    val started by rememberLifecycleStarted()
    val tabShown = LocalTabShown.current
    val dragged by gridState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(gridState, metered) {
        val direction = FeedScrollDirection()
        val views = snapshotFlow {
            val visible = gridState.layoutInfo.visibleItemsInfo
            FeedScrollView(
                eligible = started && tabShown() && !(gridState.isScrollInProgress && !dragged),
                position = gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset,
                first = visible.minOfOrNull { it.index },
                last = visible.maxOfOrNull { it.index },
                entries = currentEntries,
                watch = watch.value,
            )
        }
            .map { view -> view.copy(forward = direction.forward(view.position)) }
            .distinctUntilChanged(FeedScrollView::sameWindow)
        combine(views, metered) { view, onMetered -> if (onMetered) null else view.requests() }
            .distinctUntilChanged()
            .collect { requests -> publish(requests) }
    }
}

internal fun feedLookaheadIndices(
    firstVisible: Int,
    lastVisible: Int,
    forward: Boolean,
    size: Int,
    count: Int = FEED_VIDEO_LOOKAHEAD_CARDS,
): List<Int> = if (forward) {
    ((lastVisible + 1)..minOf(lastVisible + count, size - 1)).toList()
} else {
    ((firstVisible - 1) downTo maxOf(firstVisible - count, 0)).filter { it < size }
}

internal fun feedCardVideoRequest(post: Post, watch: PostWatchPresentation, metered: Boolean): VideoPlaybackRequest? {
    if (isPixivUgoiraPost(post)) return null
    val preview = cardPreviewPost(post, watch.positions[post.id]?.mediaNumber, watch.watched[post.id]?.post)
    val location = resolveCardVideoRef(preview)?.feedPreviewLocation(metered)?.takeIf(String::isNotBlank) ?: return null
    return VideoPlaybackRequest(location, post.id.source.requestHeaders())
}

internal class FeedScrollDirection {
    private var previous: Pair<Int, Int>? = null
    private var forward = true

    fun forward(position: Pair<Int, Int>): Boolean {
        previous?.let { (index, offset) ->
            if (position != previous) forward = position.first > index || (position.first == index && position.second > offset)
        }
        previous = position
        return forward
    }
}

private data class FeedScrollView(
    val eligible: Boolean,
    val position: Pair<Int, Int>,
    val first: Int?,
    val last: Int?,
    val entries: List<Post?>,
    val watch: PostWatchPresentation,
    val forward: Boolean = true,
) {
    fun sameWindow(other: FeedScrollView): Boolean = if (!eligible || !other.eligible) {
        eligible == other.eligible
    } else {
        first == other.first && last == other.last && forward == other.forward && entries === other.entries && watch === other.watch
    }

    fun requests(): List<VideoPlaybackRequest>? {
        if (!eligible || first == null || last == null) return null
        return feedLookaheadIndices(first, last, forward, entries.size)
            .mapNotNull { index -> entries[index]?.let { post -> feedCardVideoRequest(post, watch, metered = false) } }
    }
}
