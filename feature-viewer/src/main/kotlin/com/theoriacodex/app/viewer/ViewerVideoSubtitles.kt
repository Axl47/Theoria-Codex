@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
internal fun ViewerVideoSubtitleDelay(state: ViewerVideoState, delayMs: Long, playing: Boolean) {
    LaunchedEffect(state.player, delayMs, playing) {
        if (!playing) return@LaunchedEffect
        delay(VIEWER_SUBTITLE_DELAY_SETTLE_MS)
        runCatching { state.player?.setSubtitleDelay(delayMs) }
    }
}

internal fun viewerSubtitleBottomOverlapPx(parentHeightPx: Int, viewBottomPx: Float, liftPx: Float): Int =
    (liftPx - (parentHeightPx - viewBottomPx).coerceAtLeast(0f)).roundToInt().coerceAtLeast(0)

internal fun bindViewerSubtitleOverlay(view: PlayerView, state: ViewerVideoState, bottomOverlapPx: Int, sizePercent: Int): SubtitleView {
    val overlay = view.viewerSubtitleOverlay() ?: view.attachViewerSubtitleView(view.context)
    val reconnected = state.subtitleView !== overlay
    if (reconnected || state.subtitleSizePercent != sizePercent) overlay.applyViewerSubtitleStyle(sizePercent)
    state.subtitleView = overlay
    state.subtitleSizePercent = sizePercent
    if (reconnected) overlay.setCues(state.cues)
    overlay.setPadding(0, 0, 0, bottomOverlapPx)
    return overlay
}

private fun PlayerView.viewerSubtitleOverlay(): SubtitleView? {
    for (index in 0 until childCount) {
        val child = getChildAt(index)
        if (child is SubtitleView && child.tag == VIEWER_SUBTITLE_OVERLAY_TAG) return child
    }
    return null
}

private fun PlayerView.attachViewerSubtitleView(context: Context): SubtitleView {
    subtitleView?.visibility = View.GONE
    val overlay = SubtitleView(context).apply {
        tag = VIEWER_SUBTITLE_OVERLAY_TAG
    }
    addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    return overlay
}

private const val VIEWER_SUBTITLE_DELAY_SETTLE_MS = 250L
private const val VIEWER_SUBTITLE_OVERLAY_TAG = "viewer-subtitle-overlay"
