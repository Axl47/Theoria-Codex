package com.theoriacodex.app.search

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.theoriacodex.app.ui.components.FeedMotion
import com.theoriacodex.app.ui.components.LocalFeedMotion
import com.theoriacodex.app.viewer.LocalViewerReturnTransition
import com.theoriacodex.app.viewer.PreviewPresentationTrace
import com.theoriacodex.app.viewer.ViewerReturnTransition
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun rememberFeedCardGate(): FeedCardGate {
    val motion = rememberUpdatedState(LocalFeedMotion.current)
    val transition = rememberUpdatedState(LocalViewerReturnTransition.current)
    return remember { FeedCardGate({ motion.value }, { transition.value }) }
}

@Stable
internal class FeedCardGate(private val motion: () -> FeedMotion?, private val transition: () -> ViewerReturnTransition?) {
    private val moving: Boolean
        get() = motion()?.moving != false

    private val settling: Boolean
        get() = transition()?.mediaSettling == true

    val pacesPlayerStart: Boolean
        get() = moving

    val canStartImmediately: Boolean
        get() = !settling && !moving

    suspend fun awaitStart() {
        if (canStartImmediately) return
        awaitRest()
    }

    private suspend fun awaitRest() = coroutineScope {
        var waited by mutableStateOf(false)
        val timer = launch {
            delay(FEED_PLAYER_ACTIVATION_DELAY_MS)
            waited = true
        }
        snapshotFlow { !settling && (waited || !moving) }.first { it }
        timer.cancel()
    }
}

internal class FeedVideoActivation(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    val presentation = PreviewPresentationTrace()
    var activatedAtMs: Long? = null
        private set

    fun begin() {
        if (activatedAtMs != null) return
        activatedAtMs = clock()
        presentation.begin()
    }

    fun end() {
        activatedAtMs = null
        presentation.end()
    }
}
