package com.theoriacodex.app.viewer

import androidx.compose.animation.core.animate
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.ui.motion.TheoriaMotion
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.hasPendingGalleryMedia
import com.theoriacodex.domain.model.GalleryReadingMode
import kotlin.math.abs

internal fun ViewerPageState.swipeMediaCount(): Int {
    return if (hasPendingGalleryMedia()) maxOf(media.size, post.mediaCount ?: 2) else media.size
}

internal data class ViewerHorizontalSwipeTarget(
    val postIndex: Int,
    val mediaIndex: Int,
)

internal enum class ViewerHorizontalSwipeDirection {
    Previous,
    Next,
}

internal fun swipeTargetFrom(
    origin: ViewerHorizontalSwipeTarget,
    direction: ViewerHorizontalSwipeDirection,
    pages: List<ViewerPageState>,
    postCount: Int,
    units: ViewerUnits,
    config: ViewerScreenConfig,
    series: ViewerSeries?,
): ViewerHorizontalSwipeTarget? {
    val page = pages.getOrNull(origin.postIndex) ?: return null
    val back = direction != ViewerHorizontalSwipeDirection.Next
    val neighbor = pages.getOrNull(origin.postIndex + if (back) -1 else 1)
    val vertical = config.readingModeOf(page, series) == GalleryReadingMode.VERTICAL
    val card = if (config.hasChapterCard(page, series)) 1 else 0
    return viewerHorizontalSwipeTarget(
        currentPostIndex = origin.postIndex,
        currentPage = if (vertical) 0 else units.unitOf(origin.mediaIndex),
        pageCount = if (vertical) 1 else units.count + card,
        postCount = postCount,
        targetPostMediaCount = neighbor?.media?.size ?: 0,
        direction = direction,
        galleryMediaPending = !vertical && page.hasPendingGalleryMedia(),
        targetMediaIndex = neighbor?.let {
            if (back && config.hasChapterCard(it, series)) it.media.size else config.entryMediaIndex(it, series, back)
        } ?: 0,
        mediaIndexAt = if (back) units::lastOf else units::leadOf,
    )
}

internal fun viewerHorizontalSwipeTarget(
    currentPostIndex: Int,
    currentPage: Int,
    pageCount: Int,
    postCount: Int,
    targetPostMediaCount: Int,
    direction: ViewerHorizontalSwipeDirection,
    galleryMediaPending: Boolean = false,
    targetMediaIndex: Int = 0,
    mediaIndexAt: (Int) -> Int = { it },
): ViewerHorizontalSwipeTarget? {
    if (currentPostIndex !in 0 until postCount) return null
    if (pageCount <= 0) return null

    val step = if (direction == ViewerHorizontalSwipeDirection.Next) 1 else -1
    val page = currentPage.coerceIn(0, pageCount - 1) + step
    if (page in 0 until pageCount) return ViewerHorizontalSwipeTarget(currentPostIndex, mediaIndexAt(page))
    if (direction == ViewerHorizontalSwipeDirection.Next && galleryMediaPending) return null
    val postIndex = currentPostIndex + step
    if (postIndex !in 0 until postCount || targetPostMediaCount <= 0) return null
    return ViewerHorizontalSwipeTarget(postIndex, targetMediaIndex.coerceAtLeast(0))
}

internal fun PagerState.viewerPageExtent(): Float = (layoutInfo.pageSize + layoutInfo.pageSpacing).toFloat()

internal val VIEWER_FLING_VELOCITY = 400.dp

private const val EDGE_STRETCH_FRACTION = 0.18f

internal const val VIEWER_LANDSCAPE_COMMIT_FRACTION = 0.06f

internal fun PagerState.viewerCommitFraction(): Float {
    val viewport = layoutInfo.viewportSize
    return if (viewport.width > viewport.height) VIEWER_LANDSCAPE_COMMIT_FRACTION else TheoriaMotion.PAGE_COMMIT_FRACTION
}

internal fun viewerSwipeDecision(
    displacement: Float,
    movement: Float,
    velocity: Float,
    pageExtent: Float,
    flingVelocity: Float,
    commitFraction: Float = TheoriaMotion.PAGE_COMMIT_FRACTION,
): ViewerHorizontalSwipeDirection? {
    val deciding = when {
        abs(velocity) >= flingVelocity -> if (movement * velocity < 0f) return null else velocity
        abs(displacement) >= pageExtent * commitFraction -> displacement
        else -> return null
    }
    return if (deciding < 0f) ViewerHorizontalSwipeDirection.Next else ViewerHorizontalSwipeDirection.Previous
}

internal fun viewerEdgeStretch(displacement: Float, pageExtent: Float): Float {
    val limit = pageExtent * EDGE_STRETCH_FRACTION
    if (limit <= 0f) return 0f
    return displacement * limit / (limit + abs(displacement))
}

internal suspend fun PagerState.settleViewerPage(page: Int, velocity: Float) {
    val extent = viewerPageExtent()
    if (extent <= 0f || abs(page - currentPage) > 1) {
        animateScrollToPage(page, animationSpec = TheoriaMotion.settle)
        return
    }
    val distance = (page - currentPage - currentPageOffsetFraction) * extent
    scroll {
        var previous = 0f
        animate(0f, distance, initialVelocity = velocity, animationSpec = TheoriaMotion.settle) { value, _ ->
            scrollBy(value - previous)
            previous = value
        }
    }
    scrollToPage(page)
}

internal fun PagerState.dragViewerPage(origin: Int, target: Int?, displacement: Float) {
    val width = viewerPageExtent()
    if (width <= 0f) return
    val desired = if (target == null) 0f else {
        val distance = -displacement / width
        if (target > origin) distance.coerceIn(0f, 0.95f) else distance.coerceIn(-0.95f, 0f)
    }
    val current = currentPage - origin + currentPageOffsetFraction
    dispatchRawDelta((desired - current) * width)
}
