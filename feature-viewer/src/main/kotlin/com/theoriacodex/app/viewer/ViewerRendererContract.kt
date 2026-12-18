package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaError
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerPageShape
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity

internal fun viewerRendererEvents(
    session: ViewerSessionIdentity?,
    key: ViewerMediaKey,
    generation: Long,
    onAction: (ViewerAction) -> Unit,
    onTimelineInteractionActiveChanged: (Boolean) -> Unit,
    onDurationKnown: (Long) -> Unit,
    onPlaybackProgress: ((ViewerPlaybackProgress) -> Unit)? = null,
): ViewerRendererEvents = ViewerRendererEvents(
    onPlaybackCompleted = { session?.let { onAction(ViewerAction.PlaybackCompleted(it, key, generation)) } },
    onPlaybackLooped = { session?.let { onAction(ViewerAction.PlaybackCompleted(it, key, generation, looped = true)) } },
    onPlaybackRolledOn = { session?.let { onAction(ViewerAction.PlaybackCompleted(it, key, generation, rolledOn = true)) } },
    onError = { message -> session?.let {
        onAction(ViewerAction.MediaFailed(it, ViewerMediaError.Recoverable(key, message), generation))
    } },
    onReady = { session?.let { onAction(ViewerAction.MediaReady(it, key, generation)) } },
    onPreviewFallbackReady = { session?.let { onAction(ViewerAction.MediaReady(it, key, generation, previewFallback = true)) } },
    onLoading = { session?.let { onAction(ViewerAction.MediaReady(it, key, generation, ready = false)) } },
    onDurationKnown = { durationMs ->
        session?.let { onAction(ViewerAction.DurationKnown(it, key, generation, durationMs)) }
        onDurationKnown(durationMs)
    },
    onTogglePlayback = { onAction(ViewerAction.TogglePlayback) },
    onRestartPlayback = { onAction(ViewerAction.RestartPlayback) },
    onPlaybackIntentChanged = { onAction(if (it) ViewerAction.Play else ViewerAction.Pause) },
    onTimelineInteractionActiveChanged = onTimelineInteractionActiveChanged,
    onPlaybackProgress = onPlaybackProgress,
    onClipRangeChanged = { range -> onAction(ViewerAction.SetClipRange(range)) },
    onDecodedStill = { session?.let { onAction(ViewerAction.DecodedStill(it, key, generation)) } },
    onDecodedShape = { aspectRatio, moves ->
        session?.let { onAction(ViewerAction.DecodedShape(it, key, generation, ViewerPageShape(aspectRatio, moves))) }
    },
)

@Composable
internal fun ViewerPlayWhileStarted(key: Any?, playing: Boolean, play: () -> Unit, pause: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(key, owner, playing) {
        fun sync() = if (playing && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) play() else pause()
        val observer = LifecycleEventObserver { _, _ -> sync() }
        owner.lifecycle.addObserver(observer)
        sync()
        onDispose { owner.lifecycle.removeObserver(observer); pause() }
    }
}
