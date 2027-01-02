@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import android.graphics.drawable.Animatable
import android.graphics.Movie
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.onAnimationEnd
import coil.request.repeatCount
import com.theoriacodex.app.media.isHttpNotFound
import com.theoriacodex.app.diagnostics.MediaContainer
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.MediaFailure
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.mediaDebugRef
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun ViewerGifPlayer(
    sourceKey: SourceKey,
    locations: List<String>,
    modifier: Modifier = Modifier,
    mediaModifier: Modifier = Modifier,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    loadingPreview: (@Composable () -> Unit)? = null,
    onNotFound: ((String) -> Unit)? = null,
) {
    val state = remember(locations, controls.loadGeneration) { ViewerGifState(locations) }
    ViewerGifLoadEffect(state, sourceKey, locations, controls.isActive)
    val activeOwner = state.activeOwner(controls.restartRequest)
    ViewerGifReadinessEffect(state, controls.restartRequest, controls.isActive, events)
    ViewerGifLoadingSlot(activeOwner != null && state.paintedBy == activeOwner, modifier, loadingPreview) {
        ViewerGifContent(state, sourceKey, mediaModifier, controls, events, onNotFound)
    }
}

@Composable
private fun ViewerGifContent(
    state: ViewerGifState, sourceKey: SourceKey, mediaModifier: Modifier, controls: ViewerRendererControls, events: ViewerRendererEvents,
    onNotFound: ((String) -> Unit)?,
) {
    when (val load = state.load) {
        is ViewerGifLoad.Decoded -> ViewerGifMovie(
            load.movie, state.display, Modifier.fillMaxSize(), mediaModifier, controls,
            events.copy(onReady = { if (state.load === load) state.readyBy = load.movie.owner }),
        ) { if (state.load === load) state.paintedBy = load.movie.owner }
        is ViewerGifLoad.Streaming -> key(load.gif) {
            ViewerGifStreamed(
                load.gif, state.start, state.display, Modifier.fillMaxSize(), mediaModifier, controls,
                events.copy(onReady = { if (state.load === load) state.readyBy = load.gif.owner }),
            ) { if (state.load === load) state.paintedBy = load.gif.owner }
        }
        ViewerGifLoad.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
            ViewerPendingTimeline(controls, events, Modifier.align(Alignment.BottomCenter))
        }
        ViewerGifLoad.Undecoded -> ViewerGifFallback(state, sourceKey, Modifier.fillMaxSize(), mediaModifier, controls, events, onNotFound)
    }
}

@Composable
internal fun ViewerGifLoadingSlot(
    painted: Boolean, modifier: Modifier, loadingPreview: (@Composable () -> Unit)?, content: @Composable BoxScope.() -> Unit,
) = Box(modifier, contentAlignment = Alignment.Center) { if (!painted) loadingPreview?.invoke(); content() }

@Composable
private fun ViewerGifReadinessEffect(state: ViewerGifState, restartRequest: Long, isActive: Boolean, events: ViewerRendererEvents) {
    val latestRestart by rememberUpdatedState(restartRequest)
    val latestActive by rememberUpdatedState(isActive)
    val latestEvents by rememberUpdatedState(events)
    LaunchedEffect(state) {
        var emitted: Boolean? = null
        snapshotFlow {
            val owner = state.activeOwner(latestRestart)
            (owner != null && state.readyBy == owner) to latestActive
        }.distinctUntilChanged().collect { (ready, active) ->
            when {
                ready && (emitted != true || active) -> { emitted = true; latestEvents.onReady() }
                !ready && emitted != false && !state.failed -> { emitted = false; latestEvents.onLoading() }
            }
        }
    }
}

private class ViewerGifState(locations: List<String>) {
    var load by mutableStateOf<ViewerGifLoad>(ViewerGifLoad.Loading)
    val fallbackLocations = locations
    var fallbackIndex by mutableIntStateOf(0)
    var failed by mutableStateOf(false)
    var paintedBy by mutableStateOf<ViewerGifOwner?>(null)
    var readyBy by mutableStateOf<ViewerGifOwner?>(null)
    var start: MediaStart? = null
    var display: ViewerGifRecord? = null

    fun activeOwner(restartRequest: Long): ViewerGifOwner? = when (val current = load) {
        ViewerGifLoad.Loading -> null
        is ViewerGifLoad.Streaming -> current.gif.owner
        is ViewerGifLoad.Decoded -> current.movie.owner
        ViewerGifLoad.Undecoded -> fallbackLocations.getOrNull(fallbackIndex)?.takeIf { !failed }?.let { ViewerGifOwner.Fallback(it, restartRequest) }
    }
}

@Composable
private fun ViewerGifLoadEffect(state: ViewerGifState, source: SourceKey, locations: List<String>, current: Boolean) {
    val context = LocalContext.current
    val isCurrent by rememberUpdatedState(current)
    LaunchedEffect(current, source, locations) { if (current) markCurrentViewerGifs(context, source, locations) }
    DisposableEffect(state) { onDispose { state.start?.finish() } }
    LaunchedEffect(state, source) {
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, debug = mediaDebugRef { MediaDebugRef(source.id) })
        start.container = MediaContainer.GIF
        state.start = start
        val display = ViewerGifRecord(start)
        state.display = display
        loadViewerGif(context, source, locations, snapshotFlow { isCurrent }, start, display) { state.load = it }
    }
}

@Composable
private fun ViewerGifFallback(
    state: ViewerGifState, source: SourceKey, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents, onNotFound: ((String) -> Unit)?,
) {
    val location = state.fallbackLocations.getOrNull(state.fallbackIndex)
    Box(modifier, contentAlignment = Alignment.Center) {
        if (!state.failed && location != null) {
            ViewerGifFallbackImage(state, source, location, mediaModifier, controls, events, onNotFound)
        } else {
            Text("Could not play GIF", color = MaterialTheme.colorScheme.onBackground)
        }
    }
}

@Composable
private fun ViewerGifFallbackImage(
    state: ViewerGifState, source: SourceKey, location: String, modifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents, onNotFound: ((String) -> Unit)?,
) {
    val owner = ViewerGifOwner.Fallback(location, controls.restartRequest)
    val fallback = rememberViewerGifFallback(source, location, controls, events)
    val shown = fallback.drawable
    ViewerPlayWhileStarted(
        shown, controls.isActive && controls.isPlaying,
        play = { fallback.endsByItself = true; shown?.start() },
        pause = { fallback.endsByItself = false; shown?.stop() },
    )
    AsyncImage(
        model = fallback.request,
        contentDescription = null,
        modifier = Modifier.fillMaxSize().then(modifier), contentScale = ContentScale.Fit,
        onSuccess = {
            fallback.settled = true
            fallback.drawable = it.result.drawable as? Animatable
            state.display?.fallbackShown(it.result.dataSource)
            if (!state.failed && state.fallbackLocations.getOrNull(state.fallbackIndex) == location) {
                state.paintedBy = owner
                state.readyBy = owner
                if (fallback.drawable == null) events.onDecodedStill()
            }
        },
        onError = {
            fallback.settled = true
            Log.w(GIF_LOG_TAG, "Coil GIF fallback failed for source=$source candidate=${state.fallbackIndex + 1}/${state.fallbackLocations.size} at ${gifLocationLabel(location)}", it.result.throwable)
            if (isHttpNotFound(it.result.throwable)) onNotFound?.invoke(location)
            if (state.fallbackIndex < state.fallbackLocations.lastIndex) state.fallbackIndex += 1
            else { state.failed = true; state.start?.finish(MediaFailure.OTHER); events.onError("Could not play GIF") }
        },
    )
    if (!fallback.settled) CircularProgressIndicator()
}

private class ViewerGifFallbackPlayer(source: SourceKey, location: String, context: Context, loop: Boolean, restartRequest: Long, completed: () -> Unit) {
    var drawable by mutableStateOf<Animatable?>(null)
    var settled by mutableStateOf(false)
    var endsByItself = true
    val request: ImageRequest = MediaRequestFactory.imageRequest(context, location, source, crossfade = false, progressiveGif = ProgressiveGif.VIEWER_FALLBACK)
        .newBuilder(context)
        .repeatCount(if (loop) -1 else 0)
        .onAnimationEnd { if (!loop && endsByItself && drawable?.isRunning != true) completed() }
        .setParameter("viewerRestart", restartRequest).build()
}

@Composable
private fun rememberViewerGifFallback(
    source: SourceKey, location: String, controls: ViewerRendererControls, events: ViewerRendererEvents,
): ViewerGifFallbackPlayer {
    val context = LocalContext.current
    val completed by rememberUpdatedState(events.onPlaybackCompleted)
    val loop = controls.loopPlayback
    val fallback = remember(context, source, location, loop, controls.restartRequest) {
        ViewerGifFallbackPlayer(source, location, context, loop, controls.restartRequest) { completed() }
    }
    DisposableEffect(fallback) { onDispose { fallback.endsByItself = false } }
    return fallback
}

@Composable
internal fun ViewerGifMovie(
    decoded: ViewerGifDecoded<Movie>, display: ViewerGifRecord?, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents, onPainted: () -> Unit,
) {
    val movie = decoded.value
    val duration = remember(movie) { movie.duration().takeIf { it > 0 }?.toLong() ?: GIF_FALLBACK_DURATION_MS }
    ViewerGifCompletePlayer(
        remember(decoded, display) { ViewerGifFrameRenderer.of(decoded, display?.movieWriter(decoded.source)) },
        duration, viewerAspectRatio(movie.width(), movie.height()), modifier, mediaModifier, controls, events,
        preview = { target -> ViewerGifMoviePreview(decoded, target.coerceAtMost(duration - 1L)) },
        onPainted = onPainted,
    )
}

@Composable
internal fun ViewerGifCompletePlayer(
    renderer: ViewerGifFrameRenderer, durationMs: Long, aspectRatio: Float?, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents, preview: @Composable (Long) -> Unit,
    onPainted: () -> Unit = {},
) {
    val painted = renderer.painted
    SideEffect { if (painted) onPainted() }
    val endDrawn by remember(renderer, durationMs) { derivedStateOf { renderer.drawnRequest >= viewerGifRestMs(durationMs) } }
    val frames = rememberAnimatedFrames(
        renderer, durationMs = durationMs, controls = controls, events = events,
        availableUntilMs = viewerGifEndHeldUntilMs(durationMs, durationMs, wraps = controls.loopPlayback, endDrawn),
    )
    AnimatedFramesPlayer(frames, controls, events, aspectRatio, modifier, preview = preview) {
        ViewerGifMainCanvas(renderer, { frames.positionMs }, Modifier.fillMaxSize().then(mediaModifier))
    }
}

@Composable
private fun ViewerGifStreamed(
    gif: StreamedViewerGif, start: MediaStart?, display: ViewerGifRecord?, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents, onPainted: () -> Unit,
) {
    val timeline = gif.timeline.collectAsStateWithLifecycle().value ?: return
    val renderer = remember(gif, display) { ViewerGifFrameRenderer.of(gif, timeline.width, timeline.height, display?.streamedWriter(gif.source)) }
    val painted = renderer.painted
    SideEffect { if (painted) onPainted() }
    val endDrawn = viewerGifEndDrawn(renderer, timeline)
    val finalDrawn = viewerGifFinalDrawn(renderer, timeline, endDrawn)
    val playableUntilMs = viewerGifPlayableUntilMs(timeline, controls.loopPlayback, endDrawn, finalDrawn)
    val frames = rememberAnimatedFrames(
        gif, durationMs = timeline.durationMs, controls = controls, events = events,
        availableUntilMs = if (painted) playableUntilMs else 1L,
        durationFinal = timeline.settled && painted, lengthKnown = timeline.complete && painted,
        lengthFinal = timeline.settled && painted && finalDrawn,
    )
    LaunchedEffect(gif, frames) { snapshotFlow { frames.positionMs }.collect { gif.playheadMs = it } }
    ViewerGifStallEffect(frames, timeline, start, controls)
    val playing = controls.isActive && controls.isPlaying
    val waiting by remember(frames, timeline, playing) { derivedStateOf { timeline.waiting(frames.positionMs, playing) } }
    AnimatedFramesPlayer(
        frames, controls, events, viewerAspectRatio(timeline.width, timeline.height), modifier,
        preview = { target -> ViewerGifStreamedPreview(gif, timeline, target) },
    ) {
        val backing = if (painted) Modifier.background(Color.Black) else Modifier
        ViewerGifMainCanvas(renderer, { if (painted) frames.positionMs else 0L }, Modifier.fillMaxSize().then(backing).then(mediaModifier), refresh = gif, waiting = waiting)
    }
}

@Composable
private fun viewerGifEndDrawn(renderer: ViewerGifFrameRenderer, timeline: ViewerGifTimeline): Boolean {
    val lastFrame = timeline.lastFrame
    val endDrawn by remember(renderer, lastFrame) { derivedStateOf { renderer.drawnFrame == lastFrame } }
    return endDrawn
}

@Composable
private fun viewerGifFinalDrawn(renderer: ViewerGifFrameRenderer, timeline: ViewerGifTimeline, endDrawn: Boolean): Boolean {
    var finalDrawn by remember(renderer, timeline.lastFrame) { mutableStateOf(false) }
    LaunchedEffect(finalDrawn, endDrawn) { if (endDrawn) finalDrawn = true }
    return finalDrawn || endDrawn
}

private fun viewerGifPlayableUntilMs(timeline: ViewerGifTimeline, loop: Boolean, endDrawn: Boolean, finalDrawn: Boolean): Long =
    viewerGifEndHeldUntilMs(timeline.playableUntilMs, timeline.durationMs, wraps = loop && (finalDrawn || !timeline.settled), endDrawn)

private fun viewerGifEndHeldUntilMs(playableUntilMs: Long, durationMs: Long, wraps: Boolean, endDrawn: Boolean): Long =
    if (wraps || endDrawn) playableUntilMs else minOf(playableUntilMs, viewerGifRestMs(durationMs) + 1)

private fun viewerGifRestMs(durationMs: Long): Long = durationMs - 2

@Composable
private fun ViewerGifMoviePreview(decoded: ViewerGifDecoded<Movie>, positionMs: Long) =
    ViewerGifCanvas(remember(decoded) { ViewerGifFrameRenderer.of(decoded) }, { positionMs }, Modifier.fillMaxSize())

@Composable
private fun ViewerGifStreamedPreview(gif: StreamedViewerGif, timeline: ViewerGifTimeline, positionMs: Long) =
    ViewerGifCanvas(remember(gif) { ViewerGifFrameRenderer.of(gif, timeline.width, timeline.height) }, { positionMs }, Modifier.fillMaxSize(), refresh = gif)

@Composable
private fun ViewerGifStallEffect(frames: AnimatedFrames, timeline: ViewerGifTimeline, start: MediaStart?, controls: ViewerRendererControls) {
    if (start == null) return
    val playing by rememberUpdatedState(controls.isActive && controls.isPlaying)
    val latest by rememberUpdatedState(timeline)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(frames, start, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { start.followStalls(snapshotFlow { latest.stalled(frames.positionMs, playing) }) }
    }
}

@Composable
private fun ViewerGifMainCanvas(
    renderer: ViewerGifFrameRenderer, positionMs: () -> Long, modifier: Modifier, refresh: StreamedViewerGif? = null, waiting: Boolean = false,
) {
    ViewerGifCanvas(renderer, positionMs, modifier, refresh)
    if (!renderer.painted || waiting) CircularProgressIndicator()
}

@Composable
internal fun ViewerGifCanvas(
    renderer: ViewerGifFrameRenderer, positionMs: () -> Long, modifier: Modifier, refresh: StreamedViewerGif? = null,
) {
    val latestPosition by rememberUpdatedState(positionMs)
    DisposableEffect(renderer) { onDispose(renderer::close) }
    LaunchedEffect(renderer) { snapshotFlow { latestPosition() }.collect { renderer.request(it) } }
    LaunchedEffect(renderer, refresh) { refresh?.timeline?.collect { renderer.refresh() } }
    ViewerGifFrameCanvas({ renderer.frame }, modifier)
}

@Composable
private fun ViewerGifFrameCanvas(frame: () -> ImageBitmap?, modifier: Modifier) {
    Canvas(modifier) {
        val frame = frame() ?: return@Canvas
        val scale = minOf(size.width / frame.width, size.height / frame.height)
        val drawn = IntSize((frame.width * scale).roundToInt(), (frame.height * scale).roundToInt())
        drawImage(
            frame,
            dstOffset = IntOffset((size.width.roundToInt() - drawn.width) / 2, (size.height.roundToInt() - drawn.height) / 2),
            dstSize = drawn,
        )
    }
}
