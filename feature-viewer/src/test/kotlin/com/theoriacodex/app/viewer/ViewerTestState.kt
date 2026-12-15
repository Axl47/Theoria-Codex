package com.theoriacodex.app.viewer

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerChromeState
import com.theoriacodex.app.viewer.state.ViewerReduction
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewer

internal class ViewerTestState(initial: ViewerUiState) : MutableState<ViewerUiState> by mutableStateOf(initial) {
    val chrome = mutableStateOf(ViewerChromeState())

    fun onAction(action: ViewerAction): ViewerReduction {
        val step = reduceViewer(value, chrome.value, action)
        chrome.value = step.chrome
        value = step.reduction.state
        return step.reduction
    }
}
