package com.theoriacodex.app.viewer.state

internal fun ViewerUiState.prepareDismiss(): ViewerUiState {
    val paused = setPlaying(false).stopChannel()
    return paused.copy(
        controls = paused.controls.copy(panel = null, locked = false),
        overview = overview.copy(visible = false),
        closing = true,
    )
}

internal fun ViewerUiState.closingPresentation(): ViewerUiState = ViewerUiState(
    series = series,
    pages = pages,
    stream = stream,
    currentPageIndex = currentPageIndex,
    controls = controls.copy(
        chromeVisible = false,
        panel = null,
        slideshow = false,
        playback = controls.playback.copy(playing = false),
    ),
    visit = visit,
    blockers = blockers,
    closing = true,
)
