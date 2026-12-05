package com.theoriacodex.app.search

import android.content.Context
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import coil.imageLoader
import coil.request.Disposable
import coil.request.ImageRequest
import com.theoriacodex.app.media.isGifMediaRef
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.previewMediaDeliveryPlan
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun FeedImagePreloadEffect(entries: List<Post?>, gridState: LazyStaggeredGridState) {
    val context = LocalContext.current
    val screenWidthPx = LocalWindowInfo.current.containerSize.width
    val currentEntries by rememberUpdatedState(entries)
    LaunchedEffect(gridState, screenWidthPx) {
        val considered = HashSet<PostId>()
        val inFlight = ArrayList<Disposable>()
        try {
            snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
                .distinctUntilChanged()
                .collect { lastVisible ->
                    if (lastVisible == null || context.isMediaNetworkMetered()) return@collect
                    inFlight.removeAll(Disposable::isDisposed)
                    val ahead = currentEntries.subList(
                        (lastVisible + 1).coerceAtMost(currentEntries.size),
                        (lastVisible + 1 + PRELOAD_CARDS_AHEAD).coerceAtMost(currentEntries.size),
                    ).filterNotNull().filter { post -> considered.add(post.id) }
                    inFlight += preloadPostPreviews(context, ahead, screenWidthPx)
                }
        } finally {
            inFlight.forEach(Disposable::dispose)
        }
    }
}

fun preloadPostPreviews(context: Context, posts: List<Post>, screenWidthPx: Int): List<Disposable> {
    if (posts.isEmpty() || context.isMediaNetworkMetered()) return emptyList()
    return posts.mapNotNull { post -> preloadRequest(context, post, screenWidthPx)?.let(context.imageLoader::enqueue) }
}

private fun preloadRequest(context: Context, post: Post, screenWidthPx: Int): ImageRequest? {
    val primary = previewMediaDeliveryPlan(post).primary ?: return null
    val decodeSize = feedPreviewDecodeSize(screenWidthPx, previewAspectRatio(post))
    return buildFeedImageRequest(context, primary.location, post.id.source, decodeSize, progressiveGif = ProgressiveGif.FEED_PRELOAD.takeIf { isGifMediaRef(primary.ref) })
        .newBuilder()
        .setParameter(FEED_PRELOAD_PARAMETER, true, memoryCacheKey = null)
        .build()
}

private const val FEED_PRELOAD_PARAMETER = "theoria.feedPreload"
private const val PRELOAD_CARDS_AHEAD = 12
