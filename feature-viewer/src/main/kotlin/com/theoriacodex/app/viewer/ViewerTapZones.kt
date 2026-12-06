package com.theoriacodex.app.viewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import com.theoriacodex.app.media.awaitsVideoStream
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerPageState
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post

internal enum class ViewerTapAction { ToggleChrome, Previous, Next }

internal data class ViewerTapPress(
    val down: Offset,
    val travel: Float,
    val chromeVisible: Boolean,
    val backInsetLeft: Float,
    val backInsetRight: Float,
)

internal fun viewerTapAction(
    press: ViewerTapPress,
    size: IntSize,
    touchSlop: Float,
    zoomed: Boolean,
    turnable: Boolean,
    mode: GalleryReadingMode,
): ViewerTapAction {
    val turns = turnable && !zoomed && !press.chromeVisible && mode != GalleryReadingMode.VERTICAL && press.travel < touchSlop
    val reserved = press.down.x < press.backInsetLeft || press.down.x > size.width - press.backInsetRight
    if (!turns || reserved) return ViewerTapAction.ToggleChrome
    return when (viewerGestureColumn(press.down.x, size)) {
        ViewerGestureColumn.Center -> ViewerTapAction.ToggleChrome
        ViewerGestureColumn.Leading -> if (mode.reversed) ViewerTapAction.Next else ViewerTapAction.Previous
        ViewerGestureColumn.Trailing -> if (mode.reversed) ViewerTapAction.Previous else ViewerTapAction.Next
    }
}

internal fun viewerConfirmedTap(
    press: ViewerTapPress?,
    tapAt: Offset,
    size: IntSize,
    touchSlop: Float,
    zoomed: Boolean,
    turnable: Boolean,
    mode: GalleryReadingMode,
    chromeVisibleNow: Boolean,
): ViewerTapAction? {
    val bound = press?.takeIf { (it.down - tapAt).getDistance() <= touchSlop } ?: return ViewerTapAction.ToggleChrome
    val action = viewerTapAction(bound, size, touchSlop, zoomed = zoomed, turnable = turnable, mode = mode)
    return action.takeUnless { it == ViewerTapAction.ToggleChrome && bound.chromeVisible && !chromeVisibleNow }
}

internal fun viewerTapTurnable(page: ViewerPageState, series: ViewerSeries?): Boolean =
    series is ViewerSeries.Reading || page.media.size >= 2 || (page.hasPendingGalleryMedia() && (page.post.mediaCount ?: 0) >= 2)

internal fun viewerPlaysMotion(post: Post, mediaIndex: Int, kind: ViewerMediaKind, media: ImageRef, session: ViewerImageSession): Boolean =
    session.moves(kind, media) || (mediaIndex == 0 && post.awaitsVideoStream)

internal fun viewerTurnOffered(turnable: Boolean, playsMotion: Boolean): Boolean = turnable && !playsMotion

internal class ViewerTapTracker {
    private var down = Offset.Zero
    private var travel = 0f
    private var chromeVisible = false
    private var backInsetLeft = 0f
    private var backInsetRight = 0f
    private var finished: ViewerTapPress? = null

    fun begin(position: Offset, chromeVisible: Boolean, backInsetLeft: Float, backInsetRight: Float) {
        down = position
        travel = 0f
        this.chromeVisible = chromeVisible
        this.backInsetLeft = backInsetLeft
        this.backInsetRight = backInsetRight
    }

    fun follow(position: Offset, pointers: Int) {
        travel = if (pointers > 1) Float.POSITIVE_INFINITY else maxOf(travel, (position - down).getDistance())
    }

    fun finish() {
        finished = ViewerTapPress(down, travel, chromeVisible, backInsetLeft, backInsetRight)
    }

    fun lastPress(): ViewerTapPress? = finished
}

@Composable
internal fun Modifier.viewerTapTracking(tracker: ViewerTapTracker, chromeVisible: Boolean): Modifier {
    val currentChrome by rememberUpdatedState(chromeVisible)
    val systemGestures = WindowInsets.systemGestures
    val layoutDirection = LocalLayoutDirection.current
    return pointerInput(tracker) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            tracker.begin(
                down.position, currentChrome,
                systemGestures.getLeft(this, layoutDirection).toFloat(),
                systemGestures.getRight(this, layoutDirection).toFloat(),
            )
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.count { it.pressed }
                val pointers = maxOf(event.changes.size, 1)
                event.changes.firstOrNull { it.id == down.id }?.let { change ->
                    change.historical.forEach { tracker.follow(it.position, pointers) }
                    tracker.follow(change.position, pointers)
                }
            } while (pressed > 0)
            tracker.finish()
        }
    }
}
