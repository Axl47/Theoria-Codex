@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.core.view.children
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

@Composable
internal fun ViewerVideoSubtitleDelay(state: ViewerVideoState, delayMs: Long, playing: Boolean) {
    LaunchedEffect(state.player, delayMs, playing) {
        if (!playing) return@LaunchedEffect
        delay(VIEWER_SUBTITLE_DELAY_SETTLE_MS)
        runCatching { state.player?.setSubtitleDelay(delayMs) }
    }
}

internal fun bindViewerSubtitleOverlay(view: PlayerView, state: ViewerVideoState, bottomCoverPx: Float, sizePercent: Int): ViewerSubtitleOverlay {
    val overlay = view.children.firstNotNullOfOrNull { it as? ViewerSubtitleOverlay } ?: view.attachViewerSubtitleOverlay()
    overlay.sizePercent = sizePercent
    overlay.bottomCoverPx = bottomCoverPx
    if (state.subtitleView !== overlay) overlay.setCues(state.cues)
    state.subtitleView = overlay
    return overlay
}

private fun PlayerView.attachViewerSubtitleOverlay(): ViewerSubtitleOverlay {
    subtitleView?.visibility = View.GONE
    return ViewerSubtitleOverlay(context).also(::addView)
}

private const val VIEWER_SUBTITLE_DELAY_SETTLE_MS = 250L
