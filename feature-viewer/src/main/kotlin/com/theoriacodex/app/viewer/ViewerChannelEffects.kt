package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerBlocker
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.channelDeadline
import com.theoriacodex.app.viewer.state.viewerChannelNowMs
import kotlinx.coroutines.delay

private const val VIEWER_CHANNEL_CLOCK_RETRY_MS = 100L

@Composable
internal fun ViewerChannelEffects(uiState: ViewerUiState, screen: ViewerScreenState, inPictureInPicture: Boolean, onAction: (ViewerAction) -> Unit) {
    val dispatch by rememberUpdatedState(onAction)
    val deadline = uiState.channelDeadline()
    SideEffect {
        screen.latestState = uiState
        screen.channelDeadline = deadline
    }
    val owner = LocalLifecycleOwner.current
    val pictureInPicture by rememberUpdatedState(inPictureInPicture)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && !pictureInPicture) dispatch(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = true))
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            dispatch(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = true))
        }
    }
    val lifecycleState = owner.lifecycle.currentStateAsState().value
    LaunchedEffect(lifecycleState, inPictureInPicture) {
        if (lifecycleState.shows(inPictureInPicture)) withFrameNanos { }
        dispatch(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = !owner.lifecycle.currentState.shows(pictureInPicture)))
    }
    LaunchedEffect(deadline) {
        if (deadline == null) return@LaunchedEffect
        while (true) {
            val remainingMs = deadline.atMs - viewerChannelNowMs()
            if (remainingMs > 0L) {
                delay(remainingMs)
            } else {
                dispatch(ViewerAction.AdvanceDue(deadline.visit))
                delay(VIEWER_CHANNEL_CLOCK_RETRY_MS)
            }
        }
    }
}

private fun Lifecycle.State.shows(pictureInPicture: Boolean): Boolean =
    isAtLeast(Lifecycle.State.RESUMED) || pictureInPicture && isAtLeast(Lifecycle.State.STARTED)
