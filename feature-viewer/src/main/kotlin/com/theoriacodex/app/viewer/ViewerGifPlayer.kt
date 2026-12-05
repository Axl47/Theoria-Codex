@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
import coil.request.onAnimationEnd
import coil.request.repeatCount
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun ViewerGifPlayer(
    sourceKey: SourceKey,
    locations: List<String>,
    modifier: Modifier = Modifier,
    mediaModifier: Modifier = Modifier,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    loadingPreview: (@Composable () -> Unit)? = null,
) {
    val state = remember(locations, controls.loadGeneration) { ViewerGifState(locations) }
    ViewerGifLoadEffect(state, sourceKey, locations, controls.isActive, events)
    val activeOwner = state.activeOwner(controls.restartRequest)
    ViewerGifReadinessEffect(state, controls.restartRequest, controls.isActive, events)
    ViewerGifLoadingSlot(activeOwner != null && state.paintedBy == activeOwner, modifier, loadingPreview) {
        ViewerGifContent(state, sourceKey, mediaModifier, controls, events)
    }
}

@Composable
private fun ViewerGifContent(
    state: ViewerGifState, sourceKey: SourceKey, mediaModifier: Modifier, controls: ViewerRendererControls, events: ViewerRendererEvents,
) {
    val movie = state.movie
    val streamed = state.streamed
    when {
        movie != null -> ViewerGifMovie(
            movie, state.display, Modifier.fillMaxSize(), mediaModifier, controls,
            events.copy(onReady = { if (state.movie === movie) state.readyBy = movie.owner }),
        ) { if (state.movie === movie) state.paintedBy = movie.owner }
        streamed != null -> key(streamed) {
            ViewerGifStreamed(
                streamed, state.start, state.display, Modifier.fillMaxSize(), mediaModifier, controls,
                state.streamedEvents(streamed, events),
            ) { if (state.streamed === streamed) state.paintedBy = streamed.owner }
        }
        else -> ViewerGifFallback(state, sourceKey, Modifier.fillMaxSize(), mediaModifier, controls, events)
    }
}

private fun ViewerGifState.streamedEvents(streamed: StreamedViewerGif, events: ViewerRendererEvents): ViewerRendererEvents = events.copy(
    onReady = { if (this.streamed === streamed) readyBy = streamed.owner },
    onDurationKnown = { durationMs ->
        if (this.streamed === streamed) { reportedLength = streamed.owner to durationMs; events.onDurationKnown(durationMs) }
    },
)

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
    var movie by mutableStateOf<ViewerGifDecoded<Movie>?>(null)
    var streamed by mutableStateOf<StreamedViewerGif?>(null)
    var loading by mutableStateOf(true)
    val fallbackLocations = locations
    var fallbackIndex by mutableIntStateOf(0)
    var failed by mutableStateOf(false)
    var paintedBy by mutableStateOf<ViewerGifOwner?>(null)
    var readyBy by mutableStateOf<ViewerGifOwner?>(null)
    var reportedLength by mutableStateOf<Pair<ViewerGifOwner, Long>?>(null)
    var start: MediaStart? = null
    var display: ViewerGifRecord? = null

    fun showStreamed(next: StreamedViewerGif?, load: CoroutineScope, withdraw: (Long) -> Unit) {
        streamed = next
        if (load.isActive) load.launch(start = CoroutineStart.ATOMIC) { takeWithdrawnLength()?.let(withdraw) }
    }

    private fun takeWithdrawnLength(): Long? = reportedLength?.takeIf { (owner) -> owner != streamed?.owner }?.let { (_, durationMs) ->
        reportedLength = null
        durationMs
    }

    fun activeOwner(restartRequest: Long): ViewerGifOwner? = movie?.owner ?: streamed?.owner
        ?: fallbackLocations.getOrNull(fallbackIndex)?.takeIf { !loading && !failed }?.let { ViewerGifOwner.Fallback(it, restartRequest) }
}

@Composable
private fun ViewerGifLoadEffect(state: ViewerGifState, source: SourceKey, locations: List<String>, current: Boolean, events: ViewerRendererEvents) {
    val context = LocalContext.current
    val isCurrent by rememberUpdatedState(current)
    val latestEvents by rememberUpdatedState(events)
    LaunchedEffect(current, source, locations) { if (current) markCurrentViewerGifs(context, source, locations) }
    DisposableEffect(state) { onDispose { state.start?.finish() } }
    LaunchedEffect(state, source) {
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, debug = mediaDebugRef { MediaDebugRef(source.id) })
        start.container = MediaContainer.GIF
        state.start = start
        val display = ViewerGifRecord(start)
        state.display = display
        val show: (StreamedViewerGif?) -> Unit = { next -> state.showStreamed(next, this) { latestEvents.onDurationWithdrawn(it) } }
        var loaded: GifMovieLoadResult? = null
        val rejected = mutableSetOf<String>()
        for (attempt in 1..GIF_MOVIE_LOAD_ATTEMPTS) {
            loaded = loadFirstGifMovie(context, source, locations, attempt, snapshotFlow { isCurrent }, start, display, rejected, show)
            if (loaded != null || rejected.containsAll(locations)) break
            if (attempt < GIF_MOVIE_LOAD_ATTEMPTS) delay(GIF_MOVIE_RETRY_DELAY_MS)
        }
        if (loaded != null) start.loaded()
        state.movie = loaded?.movie
        show(null)
        state.loading = false
    }
}

@Composable
private fun ViewerGifFallback(
    state: ViewerGifState, source: SourceKey, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents,
) {
    val location = state.fallbackLocations.getOrNull(state.fallbackIndex)
    Box(modifier, contentAlignment = Alignment.Center) {
        when {
            state.loading -> {
                CircularProgressIndicator()
                ViewerPendingTimeline(controls, events, Modifier.align(Alignment.BottomCenter))
            }
            !state.failed && location != null -> ViewerGifFallbackImage(state, source, location, mediaModifier, controls, events)
            else -> Text("Could not play GIF", color = MaterialTheme.colorScheme.onBackground)
        }
    }
}

@Composable
private fun ViewerGifFallbackImage(
    state: ViewerGifState, source: SourceKey, location: String, modifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents,
) {
    val context = LocalContext.current
    val owner = ViewerGifOwner.Fallback(location, controls.restartRequest)
    var drawable by remember(location, controls.restartRequest) { mutableStateOf<android.graphics.drawable.Animatable?>(null) }
    var settled by remember(location, controls.restartRequest) { mutableStateOf(false) }
    val shown = drawable
    ViewerPlayWhileStarted(shown, controls.isActive && controls.isPlaying, { shown?.start() }, { shown?.stop() })
    AsyncImage(
        model = MediaRequestFactory.imageRequest(context, location, source, crossfade = false, progressiveGif = ProgressiveGif.VIEWER_FALLBACK).newBuilder(context)
            .repeatCount(if (controls.loopPlayback) -1 else 0)
            .onAnimationEnd { if (!controls.loopPlayback) events.onPlaybackCompleted() }
            .setParameter("viewerRestart", controls.restartRequest).build(),
        contentDescription = null,
        modifier = Modifier.fillMaxSize().then(modifier), contentScale = ContentScale.Fit,
        onSuccess = {
            settled = true
            drawable = it.result.drawable as? android.graphics.drawable.Animatable
            state.display?.fallbackShown(it.result.dataSource)
            if (!state.failed && state.fallbackLocations.getOrNull(state.fallbackIndex) == location) { state.paintedBy = owner; state.readyBy = owner }
        },
        onError = {
            settled = true
            Log.w(GIF_LOG_TAG, "Coil GIF fallback failed for source=$source candidate=${state.fallbackIndex + 1}/${state.fallbackLocations.size} at ${gifLocationLabel(location)}", it.result.throwable)
            if (state.fallbackIndex < state.fallbackLocations.lastIndex) state.fallbackIndex += 1
            else { state.failed = true; state.start?.finish(MediaFailure.OTHER); events.onError("Could not play GIF") }
        },
    )
    if (!settled) CircularProgressIndicator()
}

@Composable
private fun ViewerGifMovie(
    decoded: ViewerGifDecoded<Movie>, display: ViewerGifRecord?, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents, onPainted: () -> Unit,
) {
    val movie = decoded.value
    val duration = remember(movie) { movie.duration().takeIf { it > 0 }?.toLong() ?: GIF_FALLBACK_DURATION_MS }
    ViewerGifCompletePlayer(
        remember(movie, display) { ViewerGifFrameRenderer.of(movie, display?.movieWriter(decoded.source)) },
        duration, viewerAspectRatio(movie.width(), movie.height()), modifier, mediaModifier, controls, events,
        preview = { target -> ViewerGifMoviePreview(movie, target.coerceAtMost(duration - 1L)) },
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
    val frames = rememberAnimatedFrames(renderer, durationMs = durationMs, controls = controls, events = events)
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
    val playableUntilMs = viewerGifPlayableUntilMs(renderer, timeline, controls.loopPlayback)
    val frames = rememberAnimatedFrames(
        gif, durationMs = timeline.durationMs, controls = controls, events = events,
        availableUntilMs = if (painted) playableUntilMs else 1L,
        durationFinal = timeline.settled && painted, lengthKnown = timeline.complete && painted,
    )
    ViewerGifStallEffect(frames, timeline, start, controls)
    AnimatedFramesPlayer(
        frames, controls, events, viewerAspectRatio(timeline.width, timeline.height), modifier,
        preview = { target -> ViewerGifStreamedPreview(gif, timeline, target) },
    ) {
        val backing = if (painted) Modifier.background(Color.Black) else Modifier
        ViewerGifMainCanvas(renderer, { if (painted) frames.positionMs else 0L }, Modifier.fillMaxSize().then(backing).then(mediaModifier), refresh = gif)
    }
}

@Composable
private fun viewerGifPlayableUntilMs(renderer: ViewerGifFrameRenderer, timeline: ViewerGifTimeline, loop: Boolean): Long {
    val lastFrame = timeline.lastFrame
    val endDrawn by remember(renderer, lastFrame) { derivedStateOf { renderer.drawnFrame == lastFrame } }
    return if (loop || endDrawn) timeline.playableUntilMs else minOf(timeline.playableUntilMs, timeline.durationMs - 1)
}

@Composable
private fun ViewerGifMoviePreview(movie: Movie, positionMs: Long) =
    ViewerGifCanvas(remember(movie) { ViewerGifFrameRenderer.of(movie) }, { positionMs }, Modifier.fillMaxSize())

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
    renderer: ViewerGifFrameRenderer, positionMs: () -> Long, modifier: Modifier, refresh: StreamedViewerGif? = null,
) {
    ViewerGifCanvas(renderer, positionMs, modifier, refresh)
    if (!renderer.painted) CircularProgressIndicator()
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
