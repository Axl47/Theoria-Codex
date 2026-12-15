package com.theoriacodex.app.viewer.state

data class ViewerChromeState(val visible: Boolean = true)

data class ViewerStep(val reduction: ViewerReduction, val chrome: ViewerChromeState)

fun reduceViewer(
    state: ViewerUiState,
    chrome: ViewerChromeState,
    action: ViewerAction,
    nowMs: Long = 0L,
    finish: (ViewerReduction) -> ViewerReduction = { it },
): ViewerStep {
    val reduction = finish(reduceViewerState(state, action, nowMs, chrome.visible))
    return ViewerStep(reduction, chrome.following(state, action, reduction.state))
}

internal fun ViewerChromeState.following(before: ViewerUiState, action: ViewerAction, after: ViewerUiState): ViewerChromeState {
    val wasRunning = before.controls.slideshow
    val running = after.controls.slideshow
    val asksToStart = !wasRunning && action == ViewerAction.SetSlideshow(true)
    return when {
        after.session == null -> this
        after.session != before.session || asksToStart -> ViewerChromeState(!running)
        wasRunning != running -> ViewerChromeState(wasRunning)
        else -> ViewerChromeState(visibleAfter(action, after))
    }
}

private fun ViewerChromeState.visibleAfter(action: ViewerAction, after: ViewerUiState): Boolean = when (action) {
    ViewerAction.ToggleChrome -> !visible
    is ViewerAction.SetChromeVisible -> action.visible
    is ViewerAction.SetLocked -> visible || !action.locked
    ViewerAction.StartClip -> visible || after.controls.clip != null
    else -> visible
}
