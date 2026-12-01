@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.graphics.Movie
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import coil.compose.AsyncImage
import coil.decode.DataSource
import com.theoriacodex.app.diagnostics.MediaContainer
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaFailure
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.mediaDebugRef
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.app.media.spool.ProgressiveGif
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.delay
import coil.request.repeatCount
import coil.request.onAnimationEnd
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle

@Composable
internal fun ViewerGifPlayer(
    sourceKey: SourceKey,
    locations: List<String>,
    modifier: Modifier = Modifier,
    mediaModifier: Modifier = Modifier,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
) {
    val state = remember(locations, controls.loadGeneration) { ViewerGifState(locations) }
    ViewerGifLoadEffect(state, sourceKey, locations, controls.isActive)
    val movie = state.movie
    val streamed = state.streamed
    when {
        movie != null -> ViewerGifMovie(movie, state.movieSource, state.display, modifier, mediaModifier, controls, events)
        streamed != null -> key(streamed) { ViewerGifStreamed(streamed, state.start, state.display, modifier, mediaModifier, controls, events) }
        else -> ViewerGifFallback(state, sourceKey, modifier, mediaModifier, controls, events)
    }
}

private class ViewerGifState(locations: List<String>) {
    var movie by mutableStateOf<Movie?>(null)
    var movieSource: ViewerGifSource? = null
    var streamed by mutableStateOf<StreamedViewerGif?>(null)
    var loading by mutableStateOf(true)
    val fallbackLocations = locations
    var fallbackIndex by mutableIntStateOf(0)
    var failed by mutableStateOf(false)
    var start: MediaStart? = null
    var display: ViewerGifDisplay? = null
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
        val display = ViewerGifDisplay(start)
        state.display = display
        var loaded: GifMovieLoadResult? = null
        for (attempt in 1..GIF_MOVIE_LOAD_ATTEMPTS) {
            loaded = loadFirstGifMovie(context, source, locations, attempt, snapshotFlow { isCurrent }, start, display) { state.streamed = it }
            if (loaded != null) break
            if (attempt < GIF_MOVIE_LOAD_ATTEMPTS) delay(GIF_MOVIE_RETRY_DELAY_MS)
        }
        if (loaded != null) start.loaded()
        state.movieSource = loaded?.source
        state.movie = loaded?.movie
        state.streamed = null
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
    var drawable by remember(location, controls.restartRequest) { mutableStateOf<android.graphics.drawable.Animatable?>(null) }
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
            drawable = it.result.drawable as? android.graphics.drawable.Animatable
            state.start?.fallbackShown(it.result.dataSource)
            events.onReady()
        },
        onError = {
            Log.w(GIF_LOG_TAG, "Coil GIF fallback failed for source=$source candidate=${state.fallbackIndex + 1}/${state.fallbackLocations.size} at ${gifLocationLabel(location)}", it.result.throwable)
            if (state.fallbackIndex < state.fallbackLocations.lastIndex) state.fallbackIndex += 1
            else { state.failed = true; state.start?.finish(MediaFailure.OTHER); events.onError("Could not play GIF") }
        },
    )
}

@Composable
private fun ViewerGifMovie(
    movie: Movie, source: ViewerGifSource?, display: ViewerGifDisplay?, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents,
) {
    val duration = remember(movie) { movie.duration().takeIf { it > 0 }?.toLong() ?: GIF_FALLBACK_DURATION_MS }
    val frames = rememberAnimatedFrames(movie, durationMs = duration, controls = controls, events = events)
    AnimatedFramesPlayer(
        frames, controls, events, viewerAspectRatio(movie.width(), movie.height()), modifier,
        preview = { target -> ViewerGifMoviePreview(movie, target.coerceAtMost(duration - 1L)) },
    ) {
        ViewerGifCanvas(remember(movie, display) { ViewerGifFrameRenderer.of(movie, display, source) }, { frames.positionMs }, Modifier.fillMaxSize().then(mediaModifier), display, source)
    }
}

@Composable
private fun ViewerGifStreamed(
    gif: StreamedViewerGif, start: MediaStart?, display: ViewerGifDisplay?, modifier: Modifier, mediaModifier: Modifier,
    controls: ViewerRendererControls, events: ViewerRendererEvents,
) {
    val timeline = gif.timeline.collectAsStateWithLifecycle().value ?: return
    val renderer = remember(gif, display) { ViewerGifFrameRenderer.of(gif, timeline.width, timeline.height, display) }
    val painted by remember(renderer) { derivedStateOf { renderer.frame != null } }
    val shownControls = if (timeline.stopped) controls.copy(isPlaying = false, showControls = false, showPassiveProgress = false) else controls
    val frames = rememberAnimatedFrames(
        gif, durationMs = timeline.durationMs, controls = shownControls, events = events,
        availableUntilMs = if (painted) timeline.playableUntilMs else 1L, durationFinal = timeline.complete && painted,
    )
    ViewerGifStallEffect(frames, timeline, start, shownControls)
    AnimatedFramesPlayer(
        frames, shownControls, events, viewerAspectRatio(timeline.width, timeline.height), modifier,
        preview = { target -> ViewerGifStreamedPreview(gif, timeline, target) },
    ) {
        val backing = if (painted) Modifier.background(Color.Black) else Modifier
        ViewerGifCanvas(renderer, { if (painted) frames.positionMs else 0L }, Modifier.fillMaxSize().then(backing).then(mediaModifier), display, gif.source, refresh = gif)
        if (!painted) CircularProgressIndicator()
    }
}

@Composable
private fun ViewerGifMoviePreview(movie: Movie, positionMs: Long) =
    ViewerGifCanvas(remember(movie) { ViewerGifFrameRenderer.of(movie) }, { positionMs }, Modifier.fillMaxSize(), display = null, source = null)

@Composable
private fun ViewerGifStreamedPreview(gif: StreamedViewerGif, timeline: ViewerGifTimeline, positionMs: Long) =
    ViewerGifCanvas(remember(gif) { ViewerGifFrameRenderer.of(gif, timeline.width, timeline.height) }, { positionMs }, Modifier.fillMaxSize(), display = null, source = null, refresh = gif)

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
internal fun ViewerGifCanvas(
    renderer: ViewerGifFrameRenderer, positionMs: () -> Long, modifier: Modifier,
    display: ViewerGifDisplay?, source: ViewerGifSource?, refresh: StreamedViewerGif? = null,
) {
    val latestPosition by rememberUpdatedState(positionMs)
    DisposableEffect(renderer) { onDispose(renderer::close) }
    LaunchedEffect(renderer) { snapshotFlow { latestPosition() }.collect { renderer.request(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) } }
    LaunchedEffect(renderer, refresh) { refresh?.timeline?.collect { renderer.refresh() } }
    ViewerGifFrameCanvas({ renderer.frame ?: display?.frameFor(source) }, modifier)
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

internal fun MediaStart.fallbackShown(source: DataSource) {
    decoder = MediaDecoder.COIL
    loadedThrough(if (source == DataSource.NETWORK) MediaStartPath.NETWORK else MediaStartPath.CACHE)
    firstFrame()
    firstMotionUnmeasured()
}
