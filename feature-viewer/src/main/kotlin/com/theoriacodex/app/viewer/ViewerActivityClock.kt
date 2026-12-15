package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

@Stable
internal class ViewerActivityClock {
    var ticks by mutableIntStateOf(0)
        private set

    fun tick() {
        ticks += 1
    }
}

internal val LocalViewerActivityClock = staticCompositionLocalOf { ViewerActivityClock() }

@Composable
internal fun rememberViewerActivityClock(activity: ViewerHostActivity?): ViewerActivityClock =
    remember(activity) { activity?.viewerActivityClock ?: ViewerActivityClock() }

@Composable
internal fun Modifier.feedsViewerActivity(): Modifier {
    val clock = LocalViewerActivityClock.current
    return onPreviewKeyEvent {
        clock.tick()
        false
    }.pointerInput(clock) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent(PointerEventPass.Initial)
                clock.tick()
            }
        }
    }
}
