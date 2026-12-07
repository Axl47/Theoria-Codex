package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.ViewerSeries

internal const val VIEWER_SLIDESHOW_IMAGE_MS = 5_000L

data class ViewerDwell(val startedAtMs: Long? = null, val held: Boolean = false, val interacting: Boolean = false) {
    fun elapsed(atMs: Long): Boolean = remainingMs(atMs) == 0L

    fun remainingMs(atMs: Long): Long? = when {
        interacting -> null
        startedAtMs == null -> 0L
        else -> (startedAtMs + VIEWER_SLIDESHOW_IMAGE_MS - atMs).coerceAtLeast(0L)
    }
}

internal val ViewerUiState.dwellApplies: Boolean
    get() = controls.playbackMode == ViewerPlaybackMode.NEXT && !controls.slideshow && series !is ViewerSeries.Watching

internal fun ViewerUiState.restartsAtEnd(dwellElapsed: Boolean): Boolean =
    dwellApplies && (controls.dwell.held || !dwellElapsed)

internal fun ViewerUiState.repeatsVideo(dwellElapsed: Boolean): Boolean =
    loopsPlayback || controls.slideshow || restartsAtEnd(dwellElapsed)

internal val ViewerUiState.autoAdvanceHeld: Boolean
    get() = controls.dwell.held && dwellApplies
