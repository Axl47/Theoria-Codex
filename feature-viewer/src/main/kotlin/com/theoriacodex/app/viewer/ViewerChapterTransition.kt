package com.theoriacodex.app.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface ViewerTransition {
    val finished: PostId

    data class Crossed(override val finished: PostId, val next: PostId) : ViewerTransition

    data class SeriesEnd(override val finished: PostId) : ViewerTransition
}

internal data class ViewerChapterSpot(
    val postId: PostId,
    val postIndex: Int,
    val mediaIndex: Int,
    val lastMediaIndex: Int,
    val complete: Boolean,
    val paged: Boolean = true,
) {
    val onLastPage: Boolean get() = complete && mediaIndex == lastMediaIndex
}

@Stable
internal class ViewerChapterTransitions {
    var pending by mutableStateOf<ViewerTransition?>(null)
        private set
    private var session: ViewerSessionIdentity? = null
    private var spot: ViewerChapterSpot? = null
    private var jumpTo: PostId? = null

    fun visible(session: ViewerSessionIdentity?, hidden: Boolean): ViewerTransition? =
        pending.takeIf { !hidden && session == this.session }

    fun jump(to: PostId) {
        jumpTo = to
    }

    fun moved(to: ViewerChapterSpot, session: ViewerSessionIdentity? = null) {
        if (session != this.session) {
            this.session = session
            spot = null
            pending = null
        }
        val from = spot
        spot = to
        val changedPost = from?.postId != to.postId
        val jumped = changedPost && jumpTo == to.postId
        if (changedPost) jumpTo = null
        if (!to.paged) pending = null
        if (from == null || !to.paged || (!changedPost && (from.mediaIndex == to.mediaIndex || !from.complete))) return
        pending = ViewerTransition.Crossed(from.postId, to.postId)
            .takeIf { !jumped && from.paged && from.onLastPage && to.postIndex == from.postIndex + 1 }
    }

    fun blocked(
        origin: ViewerHorizontalSwipeTarget,
        direction: ViewerHorizontalSwipeDirection,
        pages: List<ViewerPageState>,
        series: ViewerSeries?,
        paged: Boolean,
    ) {
        val page = pages.getOrNull(origin.postIndex) ?: return
        val atEnd = origin.postIndex == pages.lastIndex && origin.mediaIndex == page.media.lastIndex && !page.hasPendingGalleryMedia()
        if (paged && series is ViewerSeries.Reading && direction == ViewerHorizontalSwipeDirection.Next && atEnd) {
            pending = ViewerTransition.SeriesEnd(page.post.id)
        }
    }

    fun dismiss(transition: ViewerTransition) {
        if (pending == transition) pending = null
    }
}

internal data class ViewerChapterCard(val finished: String, val next: String?, val missing: List<IntRange>?)

internal fun viewerChapterCard(transition: ViewerTransition, pages: List<ViewerPageState>, series: ViewerSeries.Reading): ViewerChapterCard? {
    val finished = pages.firstOrNull { it.post.id == transition.finished }?.post ?: return null
    return when (transition) {
        is ViewerTransition.SeriesEnd -> ViewerChapterCard(finished.chapterLabel(), next = null, missing = null)
        is ViewerTransition.Crossed -> pages.firstOrNull { it.post.id == transition.next }?.takeUnless { it.loadingGalleryMedia() }?.let { next ->
            ViewerChapterCard(finished.chapterLabel(), next.post.chapterLabel(), series.missingBefore[next.post.id])
        }
    }
}

internal fun Post.chapterLabel(): String = title ?: id.source.displayName()

internal fun List<IntRange>.missingChaptersLabel(): String {
    val single = singleOrNull()?.takeIf { it.first == it.last }
    if (single != null) return "Missing chapter ${single.first}"
    return "Missing chapters " + joinToString(", ") { if (it.first == it.last) "${it.first}" else "${it.first}–${it.last}" }
}

@Composable
internal fun ViewerChapterTransitionEffect(frame: ViewerFrame, screen: ViewerScreenState, config: ViewerScreenConfig) {
    val series = frame.uiState.series
    if (series !is ViewerSeries.Reading) return
    val page = frame.navigation.pages[frame.navigation.currentIndex]
    val spot = ViewerChapterSpot(
        page.post.id, frame.navigation.currentIndex, frame.selection.mediaIndex, page.media.lastIndex, !page.hasPendingGalleryMedia(),
        config.readingModeOf(page, series) != GalleryReadingMode.VERTICAL,
    )
    val session = frame.uiState.session
    LaunchedEffect(session, spot) { screen.chapterTransitions.moved(spot, session) }
}

@Composable
internal fun BoxScope.ViewerChapterTransitionCard(frame: ViewerFrame, screen: ViewerScreenState) {
    val series = frame.uiState.series as? ViewerSeries.Reading ?: return
    val hidden = frame.mediaOverviewVisible || frame.inPictureInPicture || frame.returning || frame.opening || screen.pendingDismiss
    val transition = screen.chapterTransitions.visible(frame.uiState.session, hidden) ?: return
    val card = viewerChapterCard(transition, frame.navigation.pages, series)
    LaunchedEffect(transition, card != null) {
        if (card == null) return@LaunchedEffect
        val touches = screen.touchSerial
        withTimeoutOrNull(VIEWER_CHAPTER_CARD_MS) { snapshotFlow { screen.touchSerial to screen.touching }.first { (serial, down) -> serial != touches && down } }
        screen.chapterTransitions.dismiss(transition)
    }
    if (card == null) return
    val lift = maxOf(viewerDockInset(), LocalViewerSubtitleBottomLift.current)
    Column(
        Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp).padding(bottom = lift + 16.dp)
            .clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.75f)).padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        CardLine("Finished", card.finished)
        if (card.next == null) CardCaption("No next chapter") else CardLine("Next", card.next)
        card.missing?.let { CardCaption(it.missingChaptersLabel()) }
    }
}

@Composable
private fun CardLine(label: String, title: String) {
    CardCaption(label)
    Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun CardCaption(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelMedium)
}

internal const val VIEWER_CHAPTER_CARD_MS = 2_500L
