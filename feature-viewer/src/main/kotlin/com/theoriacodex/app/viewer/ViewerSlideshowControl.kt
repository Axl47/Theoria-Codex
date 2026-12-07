package com.theoriacodex.app.viewer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.theoriacodex.app.viewer.state.VIEWER_SLIDESHOW_IMAGE_MS
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerDeadline
import com.theoriacodex.app.viewer.state.ViewerDeadlineReason
import com.theoriacodex.app.viewer.state.viewerChannelNowMs

@Composable
internal fun BoxScope.ViewerSlideshowControl(
    frame: ViewerFrame,
    deadline: ViewerDeadline?,
    chromeVisible: Boolean,
    suppressed: Boolean,
    inStripRow: Boolean,
    onAction: (ViewerAction) -> Unit,
) {
    val running = frame.uiState.controls.slideshow
    val still = deadline?.takeIf { it.reason == ViewerDeadlineReason.STILL }
    val elapsed = remember { Animatable(0f) }
    LaunchedEffect(still) {
        if (still == null) return@LaunchedEffect elapsed.snapTo(0f)
        val remainingMs = (still.atMs - viewerChannelNowMs()).coerceIn(0L, VIEWER_SLIDESHOW_IMAGE_MS)
        elapsed.snapTo(1f - remainingMs.toFloat() / VIEWER_SLIDESHOW_IMAGE_MS)
        elapsed.animateTo(1f, tween(remainingMs.toInt(), easing = LinearEasing))
    }
    if (still != null) {
        ViewerPassiveProgressBar({ (elapsed.value * VIEWER_SLIDESHOW_IMAGE_MS).toLong() }, VIEWER_SLIDESHOW_IMAGE_MS, Modifier.align(Alignment.BottomCenter))
    }
    ViewerFooterButton(
        frame.selection, chromeVisible, visible = chromeVisible && frame.offersSlideshow && !suppressed, alignment = Alignment.BottomEnd,
        icon = if (running) Icons.Default.Pause else Icons.Default.PlayArrow,
        contentDescription = if (running) "Stop slideshow" else "Start slideshow", testTag = "viewer-slideshow", inStripRow = inStripRow,
        onClick = { onAction(ViewerAction.SetSlideshow(!running)) },
    )
}

internal val ViewerFrame.offersSlideshow: Boolean
    get() = uiState.controls.slideshow || !uiState.controls.playback.available
