package com.theoriacodex.app.viewer

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import com.theoriacodex.app.media.awaitsVideoStream
import com.theoriacodex.app.media.isEpisode
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.viewerMediaKind
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
internal fun ViewerMediaContent(
    post: Post,
    media: ImageRef,
    key: ViewerMediaKey,
    kind: ViewerMediaKind,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    videoOptions: ViewerVideoOptions,
    videoPositions: ViewerVideoPositions,
    imageSession: ViewerImageSession,
    pixivUgoiraClient: PixivUgoiraClient?,
    modifier: Modifier,
    onRequestMediaRecovery: ViewerMediaRecoveryRequest?,
    onDecodedMotion: (Boolean?) -> Unit = {},
    spread: ViewerSpread? = null,
) {
    val wanted = controls.isActive || controls.isPreloading
    val lookingUp = videoOptions.resolution.pending && wanted
    if (post.isEpisode && post.awaitsVideoStream) return ViewerLookupSpinner(lookingUp)
    val onNotFound: ((String) -> Unit)? = onRequestMediaRecovery?.let { recovery ->
        { location -> imageSession.recoverOnce(post, key.mediaIndex, media.copy(url = location), recovery::ask) }
    }
    when (kind) {
        ViewerMediaKind.UGOIRA -> if (pixivUgoiraClient != null) PixivUgoiraPlayer(
            postId = post.id.sourcePostId, client = pixivUgoiraClient, controls = controls, events = events,
            contentDescription = post.title ?: post.id.sourcePostId, sizeBucket = UgoiraSizeBucket.VIEWER,
            modifier = Modifier.fillMaxSize(), mediaModifier = modifier,
            loadingPreview = { ViewerLoadingPreview(post, media) },
        )
        ViewerMediaKind.VIDEO -> {
            val context = LocalContext.current
            val demand = rememberViewerMediaDemand(key, controls.isActive, controls.isPreloading, videoOptions.resolution)
            if (rememberStandInClipHold(post, media, videoOptions.resolution.pending, wanted)) {
                ViewerLoadingPreview(post, media, modifier)
                ViewerLookupSpinner(lookingUp)
            } else ViewerVideoPlayer(
                media = media, postId = post.id, sourceKey = post.id.source, demand = demand,
                quality = videoOptions.quality, qualityHeight = videoOptions.height, streamLabel = videoOptions.streamLabel,
                playbackDiagnosticsEnabled = videoOptions.diagnosticsEnabled,
                terminalMessage = videoOptions.terminalMessage,
                modifier = Modifier.fillMaxSize(), mediaModifier = modifier,
                aspectRatio = viewerMediaAspectRatio(post, media),
                controls = controls, events = events,
                mediaKey = key, positions = videoPositions,
                loadingPreview = if (post.isEpisode) null else { { ViewerLoadingPreview(post, media, modifier) } },
                episode = videoOptions.episode?.takeIf { media.streams.isNotEmpty() }?.let { options ->
                    ViewerEpisodeStreams(
                        options.attempts, media.streams.map { it.label }, options.pickedLabel, options.linksResolvedAtMs,
                        ask = { onRequestMediaRecovery?.recoverStreams(post, media) ?: ViewerMediaRecovery.NOTHING_NEW },
                        fallBack = options.fallBack,
                        next = options.next,
                        held = { label -> media.streams.firstOrNull { it.label == label }?.url?.let { context.videoPlaybackInfrastructureOrNull()?.isRateLimited(it) } == true },
                    )
                },
                subtitleTuning = videoOptions.subtitleTuning,
                onNotFound = onNotFound.takeIf { media.streams.isEmpty() },
            )
        }
        ViewerMediaKind.GIF -> {
            val locations = remember(post, media, controls.loadGeneration) { viewerGifLocations(post, media) }
            ViewerGifPlayer(
                sourceKey = post.id.source, locations = locations,
                modifier = Modifier.fillMaxSize(), mediaModifier = modifier,
                controls = controls, events = events,
                loadingPreview = { ViewerLoadingPreview(post, media, modifier) },
                onNotFound = onNotFound,
            )
        }
        else -> ViewerPageImages(
            post, media, key, kind.animated, spread, controls, events, imageSession, modifier, onRequestMediaRecovery, onDecodedMotion,
            awaitsVideo = lookingUp && key.mediaIndex == 0 && post.awaitsVideoStream,
        )
    }
}

@Composable
private fun ViewerLookupSpinner(lookingUp: Boolean) {
    if (lookingUp) CircularProgressIndicator()
}

internal fun viewerRendererMediaKind(post: Post, media: ImageRef, hasUgoiraClient: Boolean): ViewerMediaKind =
    viewerMediaKind(post, media).takeUnless { it == ViewerMediaKind.UGOIRA && !hasUgoiraClient } ?: ViewerMediaKind.IMAGE

@Composable
internal fun rememberStandInClipHold(post: Post, media: ImageRef, resolutionPending: Boolean, active: Boolean): Boolean {
    val standIn = resolutionPending && media.isStandInVideo()
    var holding by remember(post.id) { mutableStateOf(standIn) }
    val eligible by rememberUpdatedState(active)
    if (holding) LaunchedEffect(post.id, standIn) {
        if (standIn) {
            snapshotFlow { eligible }.first { it }
            delay(STAND_IN_CLIP_HOLD_MS)
        }
        holding = false
    }
    return holding && standIn
}

internal const val STAND_IN_CLIP_HOLD_MS = 400L
