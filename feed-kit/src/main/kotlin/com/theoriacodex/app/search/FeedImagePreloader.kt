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
import com.theoriacodex.app.media.MediaDeliveryActivation
import com.theoriacodex.app.media.MediaDeliveryCandidate
import com.theoriacodex.app.media.isAnimatedImageMediaRef
import com.theoriacodex.app.media.isGifMediaRef
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.mediaNetworkMeteredChanges
import com.theoriacodex.app.media.previewMediaDeliveryPlan
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.app.viewer.FEED_VIDEO_LOOKAHEAD_SETTLE_MS
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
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
                    inFlight += preloadPostPreviews(context, ahead.filterNot(::startsAnimated), screenWidthPx)
                }
        } finally {
            inFlight.forEach(Disposable::dispose)
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
internal fun FeedAnimationLookaheadEffect(previews: Flow<List<Post>>, feedLoaded: Flow<Boolean>, isRateLimited: (url: String) -> Boolean) {
    val context = LocalContext.current
    val screenWidthPx = LocalWindowInfo.current.containerSize.width
    LaunchedEffect(previews, feedLoaded, screenWidthPx) {
        val done = HashSet<String>()
        combine(previews, feedLoaded, context.mediaNetworkMeteredChanges()) { ahead, loaded, metered ->
            ahead.takeIf { loaded && !metered }.orEmpty()
        }.distinctUntilChanged().debounce(FEED_VIDEO_LOOKAHEAD_SETTLE_MS).collectLatest { ahead ->
            if (ahead.isEmpty()) return@collectLatest
            val animations = ahead.mapNotNull { post -> cardAnimation(post)?.let { post to it } }
            done.retainAll(animations.mapTo(HashSet()) { (_, animation) -> animation.location })
            animations.forEach { (post, animation) ->
                if (animation.location in done || isRateLimited(animation.location)) return@forEach
                context.imageLoader.execute(preloadRequest(context, post, animation, feedPreviewDecodeSize(screenWidthPx, previewAspectRatio(post))))
                done += animation.location
            }
        }
    }
}

private fun cardAnimation(post: Post): MediaDeliveryCandidate? {
    val plan = previewMediaDeliveryPlan(post)
    return plan.candidates.firstOrNull { it.activation == MediaDeliveryActivation.ANIMATION_UPGRADE }
        ?: plan.primary?.takeIf { isAnimatedImageMediaRef(it.ref) }
}

private fun startsAnimated(post: Post): Boolean =
    previewMediaDeliveryPlan(post).primary?.let { isAnimatedImageMediaRef(it.ref) } == true

fun preloadPostPreviews(context: Context, posts: List<Post>, screenWidthPx: Int): List<Disposable> =
    preloadPostPreviews(context, posts) { post -> feedPreviewDecodeSize(screenWidthPx, previewAspectRatio(post)) }

internal fun preloadPostPreviews(context: Context, posts: List<Post>, decodeSize: (Post) -> FeedPreviewDecodeSize): List<Disposable> {
    if (posts.isEmpty() || context.isMediaNetworkMetered()) return emptyList()
    return posts.mapNotNull { post ->
        previewMediaDeliveryPlan(post).primary?.let { primary -> context.imageLoader.enqueue(preloadRequest(context, post, primary, decodeSize(post))) }
    }
}

private fun preloadRequest(context: Context, post: Post, candidate: MediaDeliveryCandidate, decodeSize: FeedPreviewDecodeSize): ImageRequest {
    return buildFeedImageRequest(context, candidate.location, post.id.source, decodeSize, progressiveGif = ProgressiveGif.FEED_PRELOAD.takeIf { isGifMediaRef(candidate.ref) })
        .newBuilder()
        .setParameter(FEED_PRELOAD_PARAMETER, true, memoryCacheKey = null)
        .build()
}

private const val FEED_PRELOAD_PARAMETER = "theoria.feedPreload"
private const val PRELOAD_CARDS_AHEAD = 12
