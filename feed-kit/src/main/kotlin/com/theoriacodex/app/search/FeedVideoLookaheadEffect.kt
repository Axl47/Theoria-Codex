package com.theoriacodex.app.search

import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.media.feedPreviewLocation
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.isPixivUgoiraPost
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.viewer.FEED_VIDEO_LOOKAHEAD_CARDS
import com.theoriacodex.app.viewer.VideoPlaybackRequest
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun FeedVideoLookaheadEffect(entries: List<Post?>, gridState: LazyStaggeredGridState) {
    val context = LocalContext.current
    val currentEntries by rememberUpdatedState(entries)
    LaunchedEffect(gridState) {
        val lookahead = context.videoPlaybackInfrastructure().feedVideoLookahead
        val direction = FeedScrollDirection()
        try {
            snapshotFlow {
                val visible = gridState.layoutInfo.visibleItemsInfo
                FeedViewport(visible.minOfOrNull { it.index }, visible.maxOfOrNull { it.index }, currentEntries)
            }
                .distinctUntilChanged { old, new -> old.first == new.first && old.last == new.last && old.entries === new.entries }
                .collect { viewport ->
                    val first = viewport.first ?: return@collect lookahead.stop()
                    val last = viewport.last ?: return@collect lookahead.stop()
                    val metered = context.isMediaNetworkMetered()
                    val window = feedLookaheadIndices(first, last, direction.forward(first), viewport.entries.size)
                        .mapNotNull { index -> viewport.entries[index]?.let { post -> feedCardVideoRequest(post, metered) } }
                    lookahead.update(window)
                }
        } finally {
            lookahead.stop()
        }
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

internal fun feedCardVideoRequest(post: Post, metered: Boolean): VideoPlaybackRequest? {
    if (isPixivUgoiraPost(post)) return null
    val location = resolveCardVideoRef(post)?.feedPreviewLocation(metered)?.takeIf(String::isNotBlank) ?: return null
    return VideoPlaybackRequest(location, post.id.source.requestHeaders())
}

internal class FeedScrollDirection {
    private var previousFirst: Int? = null
    private var forward = true

    fun forward(firstVisible: Int): Boolean {
        previousFirst?.let { previous -> if (firstVisible != previous) forward = firstVisible > previous }
        previousFirst = firstVisible
        return forward
    }
}

private class FeedViewport(val first: Int?, val last: Int?, val entries: List<Post?>)
