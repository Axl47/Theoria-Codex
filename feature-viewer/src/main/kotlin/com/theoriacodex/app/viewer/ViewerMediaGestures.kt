package com.theoriacodex.app.viewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.model.GalleryReadingMode
import kotlin.math.abs

internal data class ViewerMediaGestureActions(
    val seek: (Long) -> Unit,
    val zoom: ((Offset?) -> Unit)?,
    val toggleControls: () -> Unit,
    val showInfo: () -> Unit,
    val hold: ((Boolean) -> Unit)? = null,
    val turn: ((ViewerHorizontalSwipeDirection) -> Unit)? = null,
)

@Composable
internal fun Modifier.viewerMediaGestures(
    mediaKey: ViewerMediaKey,
    active: Boolean,
    seekable: Boolean,
    zoomed: Boolean,
    chromeVisible: Boolean,
    touchExplorationEnabled: Boolean,
    actions: ViewerMediaGestureActions,
    readingMode: GalleryReadingMode = GalleryReadingMode.LEFT_TO_RIGHT,
    description: String? = "Media actions",
): Modifier {
    val currentActions by rememberUpdatedState(actions)
    val currentZoomed by rememberUpdatedState(zoomed)
    val currentActive by rememberUpdatedState(active)
    val currentMode by rememberUpdatedState(readingMode)
    val currentChrome by rememberUpdatedState(chromeVisible)
    val tracker = remember { ViewerTapTracker() }
    val gestures = viewerTapTracking(tracker, chromeVisible).pointerInput(mediaKey, seekable, touchExplorationEnabled) {
        detectTapGestures(
            onDoubleTap = { offset -> currentActions.doubleTap(offset, size, seekable, currentZoomed) },
            onTap = { offset ->
                if (!touchExplorationEnabled) {
                    val press = tracker.lastPress()
                    currentActions.tap(press, offset, size, viewConfiguration.touchSlop, currentZoomed, currentActive, currentMode, currentChrome)
                }
            },
            onLongPress = { currentActions.hold?.invoke(true) ?: currentActions.showInfo() },
            onPress = {
                tryAwaitRelease()
                currentActions.hold?.invoke(false)
            },
        )
    }
    if (!active) return gestures
    return gestures.semantics(mergeDescendants = description == null) {
        description?.let { contentDescription = it }
        onClick(label = "Media information") { actions.showInfo(); true }
        customActions = mediaAccessibilityActions(seekable, zoomed, chromeVisible, touchExplorationEnabled, actions)
    }
}

internal enum class ViewerGestureColumn { Leading, Center, Trailing }

internal fun viewerGestureColumn(x: Float, size: IntSize): ViewerGestureColumn {
    val ratio = if (size.width > 0) x / size.width.toFloat() else 0.5f
    val outer = if (size.width > size.height) 0.22f else 0.35f
    return when {
        ratio <= outer -> ViewerGestureColumn.Leading
        ratio >= 1f - outer -> ViewerGestureColumn.Trailing
        else -> ViewerGestureColumn.Center
    }
}

private fun ViewerMediaGestureActions.tap(
    press: ViewerTapPress?,
    tapAt: Offset,
    size: IntSize,
    touchSlop: Float,
    zoomed: Boolean,
    active: Boolean,
    mode: GalleryReadingMode,
    chromeVisible: Boolean,
) {
    when (viewerConfirmedTap(press, tapAt, size, touchSlop, zoomed, active && turn != null, mode, chromeVisible)) {
        ViewerTapAction.Previous -> turn?.invoke(ViewerHorizontalSwipeDirection.Previous)
        ViewerTapAction.Next -> turn?.invoke(ViewerHorizontalSwipeDirection.Next)
        ViewerTapAction.ToggleChrome -> toggleControls()
        null -> Unit
    }
}

private fun ViewerMediaGestureActions.doubleTap(offset: Offset, size: IntSize, seekable: Boolean, zoomed: Boolean) {
    val column = viewerGestureColumn(offset.x, size)
    if (zoomed || !seekable || column == ViewerGestureColumn.Center) {
        zoom?.invoke(offset)
        return
    }
    when (column) {
        ViewerGestureColumn.Leading -> seek(-10_000L)
        ViewerGestureColumn.Center -> Unit
        ViewerGestureColumn.Trailing -> seek(10_000L)
    }
}

internal fun mediaAccessibilityActions(
    seekable: Boolean,
    zoomed: Boolean,
    chromeVisible: Boolean,
    touchExplorationEnabled: Boolean,
    actions: ViewerMediaGestureActions,
): List<CustomAccessibilityAction> = buildList {
    if (seekable) {
        add(CustomAccessibilityAction("Rewind 10 seconds") { actions.seek(-10_000L); true })
        add(CustomAccessibilityAction("Forward 10 seconds") { actions.seek(10_000L); true })
    }
    actions.zoom?.let { zoom -> add(CustomAccessibilityAction(if (zoomed) "Reset zoom" else "Zoom in") { zoom(null); true }) }
    actions.turn?.takeUnless { zoomed }?.let { turn ->
        add(CustomAccessibilityAction("Next page") { turn(ViewerHorizontalSwipeDirection.Next); true })
        add(CustomAccessibilityAction("Previous page") { turn(ViewerHorizontalSwipeDirection.Previous); true })
    }
    if (!touchExplorationEnabled) {
        add(CustomAccessibilityAction(if (chromeVisible) "Hide controls" else "Show controls") {
            actions.toggleControls(); true
        })
    }
}

internal data class ViewerGestureConfig(
    val enabled: Boolean,
    val levels: ViewerLevelControls? = null,
    val volumeAdjustable: Boolean = false,
    val holdScrub: ViewerHoldScrub? = null,
    val reservedBottomPx: Float = 0f,
    val verticalScroll: ViewerVerticalScroll? = null,
)

internal class ViewerVerticalScroll(val atTop: () -> Boolean, val atEnd: () -> Boolean)

internal interface ViewerGestureHandler {
    fun onPress()
    fun onHorizontalDrag(displacement: Float)
    fun onHorizontalRelease(displacement: Float, velocity: Float)
    fun onDismissDrag(x: Float, y: Float, height: Float)
    fun onDismissRelease(velocityY: Float)
    fun onInfoSwipe()
    fun onGestureEnd()
    fun onLevelLimit()
    fun onScrubStart()
    fun onScrubEnd()
}

@Composable
internal fun Modifier.viewerGestures(config: ViewerGestureConfig, handler: ViewerGestureHandler): Modifier {
    val currentConfig by rememberUpdatedState(config)
    val currentHandler by rememberUpdatedState(handler)
    val systemGestures = WindowInsets.systemGestures
    val layoutDirection = LocalLayoutDirection.current
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val gesture = currentConfig
            if (!gesture.enabled || down.position.y > size.height - gesture.reservedBottomPx) return@awaitEachGesture
            val onBackEdge = down.position.x < systemGestures.getLeft(this, layoutDirection) ||
                down.position.x > size.width - systemGestures.getRight(this, layoutDirection)
            currentHandler.onPress()
            when (val end = readViewerGesture(down, gesture, onBackEdge) { currentHandler }) {
                is ViewerGestureEnd.Horizontal -> currentHandler.onHorizontalRelease(end.x, end.velocity)
                is ViewerGestureEnd.Dismiss -> { currentHandler.onDismissRelease(end.velocityY); currentHandler.onGestureEnd() }
                ViewerGestureEnd.Info -> { currentHandler.onInfoSwipe(); currentHandler.onGestureEnd() }
                ViewerGestureEnd.None -> currentHandler.onGestureEnd()
            }
        }
    }
}

private sealed interface ViewerGestureEnd {
    data class Horizontal(val x: Float, val velocity: Float) : ViewerGestureEnd
    data class Dismiss(val velocityY: Float) : ViewerGestureEnd
    data object Info : ViewerGestureEnd
    data object None : ViewerGestureEnd
}

private enum class ViewerGestureMode { Pending, Horizontal, Scrub, Level, Dismiss, Info, Held, Scroll }

private fun ViewerGestureColumn.levelControl(config: ViewerGestureConfig): ViewerLevelControl? = when {
    config.levels == null -> null
    this == ViewerGestureColumn.Leading -> ViewerLevelControl.Brightness
    this == ViewerGestureColumn.Trailing && config.volumeAdjustable -> ViewerLevelControl.Volume
    else -> null
}

private suspend fun AwaitPointerEventScope.readViewerGesture(
    down: PointerInputChange,
    config: ViewerGestureConfig,
    onBackEdge: Boolean,
    handler: () -> ViewerGestureHandler,
): ViewerGestureEnd {
    val tracker = VelocityTracker().apply { addPointerInputChange(down) }
    val gesture = ViewerGestureTracker(
        column = viewerGestureColumn(down.position.x, size),
        config = config,
        onBackEdge = onBackEdge,
        handler = handler,
        touchSlop = viewConfiguration.touchSlop,
        longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis,
        downUptimeMs = down.uptimeMillis,
        levelRange = (size.height * 0.6f).coerceAtLeast(1f),
        height = size.height.toFloat(),
    )
    try {
        while (true) {
            val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                ?.takeIf { it.id == down.id } ?: return ViewerGestureEnd.None
            if (!change.pressed && change.isConsumed) return ViewerGestureEnd.None
            tracker.addPointerInputChange(change)
            gesture.follow(change)
            if (!change.pressed) {
                val velocity = viewerReleaseVelocity(
                    tracker.calculateVelocity(), gesture.travel, change.uptimeMillis - down.uptimeMillis,
                )
                return gesture.end(velocity, VIEWER_INFO_SWIPE_DISTANCE.toPx(), VIEWER_FLING_VELOCITY.toPx())
            }
        }
    } finally {
        config.levels?.end()
        config.holdScrub?.end(released = false)
        if (gesture.scrubbing) handler().onScrubEnd()
    }
}

private class ViewerGestureTracker(
    private val column: ViewerGestureColumn,
    private val config: ViewerGestureConfig,
    private val onBackEdge: Boolean,
    private val handler: () -> ViewerGestureHandler,
    private val touchSlop: Float,
    private val longPressTimeoutMs: Long,
    private val downUptimeMs: Long,
    private val levelRange: Float,
    private val height: Float,
) {
    private val levelControl = column.levelControl(config)
    private var mode = ViewerGestureMode.Pending
    private var x = 0f
    private var y = 0f
    private var atLimit = false
    val scrubbing: Boolean get() = mode == ViewerGestureMode.Scrub
    val travel: Offset get() = Offset(x, y)

    fun follow(change: PointerInputChange) {
        val delta = change.position - change.previousPosition
        x += delta.x
        y += delta.y
        val locking = mode == ViewerGestureMode.Pending
        if (locking) mode = lockedMode(change.uptimeMillis - downUptimeMs)
        when (mode) {
            ViewerGestureMode.Horizontal -> handler().onHorizontalDrag(x)
            ViewerGestureMode.Scrub -> {
                if (locking) handler().onScrubStart()
                config.holdScrub?.drag(x)
            }
            ViewerGestureMode.Level -> followLevel(if (locking) y else delta.y, begin = locking)
            ViewerGestureMode.Dismiss -> handler().onDismissDrag(x, y, height)
            ViewerGestureMode.Info, ViewerGestureMode.Held -> Unit
            ViewerGestureMode.Pending, ViewerGestureMode.Scroll -> return
        }
        change.consume()
    }

    private fun lockedMode(pressedForMs: Long): ViewerGestureMode {
        val horizontal = abs(x) > touchSlop && abs(x) > abs(y) * 1.25f
        val vertical = abs(y) > touchSlop && abs(y) > abs(x) * 1.25f
        return when {
            !horizontal && !vertical -> ViewerGestureMode.Pending
            config.holdScrub?.holding == true -> if (horizontal) ViewerGestureMode.Scrub else ViewerGestureMode.Held
            pressedForMs >= longPressTimeoutMs -> ViewerGestureMode.Held
            horizontal -> if (onBackEdge) ViewerGestureMode.Held else ViewerGestureMode.Horizontal
            config.verticalScroll != null -> verticalGalleryMode(config.verticalScroll)
            levelControl != null -> ViewerGestureMode.Level
            y > 0f -> ViewerGestureMode.Dismiss
            else -> ViewerGestureMode.Info
        }
    }

    private fun verticalGalleryMode(scroll: ViewerVerticalScroll): ViewerGestureMode = when {
        y > 0f && scroll.atTop() -> ViewerGestureMode.Dismiss
        y < 0f && scroll.atEnd() -> ViewerGestureMode.Info
        else -> ViewerGestureMode.Scroll
    }

    private fun followLevel(deltaY: Float, begin: Boolean) {
        val levels = config.levels ?: return
        val control = levelControl ?: return
        if (begin) levels.begin(control)
        levels.drag(-deltaY / levelRange)
        val limit = levels.isAtLimit()
        if (limit && !atLimit && !begin) handler().onLevelLimit()
        atLimit = limit
    }

    fun end(velocity: Velocity, infoDistance: Float, flingVelocity: Float): ViewerGestureEnd = when (mode) {
        ViewerGestureMode.Horizontal -> ViewerGestureEnd.Horizontal(x, velocity.x)
        ViewerGestureMode.Scrub -> {
            config.holdScrub?.end(released = true)
            ViewerGestureEnd.None
        }
        ViewerGestureMode.Dismiss -> ViewerGestureEnd.Dismiss(velocity.y)
        ViewerGestureMode.Info ->
            if (y <= -infoDistance || velocity.y <= -flingVelocity) ViewerGestureEnd.Info else ViewerGestureEnd.None
        ViewerGestureMode.Level, ViewerGestureMode.Held, ViewerGestureMode.Pending, ViewerGestureMode.Scroll -> ViewerGestureEnd.None
    }
}

private val VIEWER_INFO_SWIPE_DISTANCE = 64.dp

internal const val VIEWER_FLICK_WINDOW_MS = 150L

internal fun viewerReleaseVelocity(tracked: Velocity, travel: Offset, durationMs: Long): Velocity {
    if (durationMs !in 1..VIEWER_FLICK_WINDOW_MS) return tracked
    val perSecond = 1000f / durationMs
    fun faster(tracked: Float, average: Float) = if (abs(average) > abs(tracked)) average else tracked
    return Velocity(faster(tracked.x, travel.x * perSecond), faster(tracked.y, travel.y * perSecond))
}

private fun ViewerLevelControls.isAtLimit(): Boolean =
    feedback?.takeIf { it.available }?.fraction?.let { it <= 0f || it >= 1f } == true
