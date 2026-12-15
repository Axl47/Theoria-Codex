package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.ViewerSeries

internal const val VIEWER_SLIDESHOW_IMAGE_MS = 5_000L

internal val ViewerUiState.playsNext: Boolean
    get() = controls.playbackMode == ViewerPlaybackMode.NEXT && !controls.slideshow && series !is ViewerSeries.Watching

internal val ViewerUiState.advancing: Boolean
    get() = controls.slideshow || playsNext

internal val ViewerUiState.advanceOpen: Boolean
    get() = gateOpen && (controls.slideshow || (!controls.playNextHeld && !channel.paused))

internal val ViewerUiState.repeatsVideo: Boolean
    get() = loopsPlayback || advancing

internal val ViewerUiState.autoAdvanceHeld: Boolean
    get() = controls.playNextHeld && playsNext
