package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.SuccessResult
import com.theoriacodex.app.media.isHttpNotFound
import com.theoriacodex.app.media.MediaDeliveryCandidate
import com.theoriacodex.app.media.MediaDeliveryActivation
import com.theoriacodex.app.media.viewerMediaDeliveryPlan
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey

internal data class ViewerPageShape(val aspectRatio: Float, val moves: Boolean)

internal class ViewerImageSession {
    val loadedLocations = mutableSetOf<String>()
    val recoveryRequests = mutableSetOf<String>()
    val stills = mutableStateSetOf<ImageRef>()
    val shapes = mutableStateMapOf<ImageRef, ViewerPageShape>()
    val failedImages = mutableStateSetOf<ImageRef>()

    fun record(media: ImageRef, shape: ViewerPageShape) {
        if (shapes[media] != shape) shapes[media] = shape
    }

    fun isAnimated(kind: ViewerMediaKind, media: ImageRef): Boolean = kind.animated && media !in stills
}

@Composable
internal fun ViewerImageRenderer(
    post: Post,
    media: ImageRef,
    key: ViewerMediaKey,
    animated: Boolean,
    modifier: Modifier,
    mediaModifier: Modifier,
    controls: ViewerRendererControls,
    events: ViewerRendererEvents,
    imageSession: ViewerImageSession,
    onImageRecovery: ((Post, ImageRef) -> Unit)?,
    onPainted: ((Size) -> Unit)? = null,
    onDecodedMotion: (Boolean?) -> Unit = {},
    spinnerModifier: Modifier = Modifier,
    fillWidth: Boolean = false,
    description: String = post.title ?: post.id.sourcePostId,
) {
    val context = LocalContext.current
    val pageWidthPx = if (fillWidth) LocalWindowInfo.current.containerSize.width else null
    val generation = controls.loadGeneration
    val candidates = remember(post, media, generation) { viewerMediaDeliveryPlan(post, media).candidates }
    val state = remember(key, generation, candidates) { ViewerImageState() }
    val painted = remember(key) { mutableStateOf<MemoryCache.Key?>(null) }
    val candidate = candidates.getOrNull(state.index)
    val location = candidate?.location
    val model = remember(context, location, post.id.source, generation, pageWidthPx) {
        location?.let {
            viewerRendererRequest(context, it, post.id.source, pageWidthPx).newBuilder()
                .placeholderMemoryCacheKey(painted.value).build()
        }
    }
    ViewerImageUpgrade(candidates, state, post.id.source, imageSession, pageWidthPx)
    val onReady = { state.ready(location, imageSession, events) }
    val onError = { error: Throwable -> state.failed(error, post, media, key, candidate, candidates.size, imageSession, onImageRecovery, events) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (!state.visible) ViewerLoadingPreview(post, media, mediaModifier)
        key(generation) {
            when {
                animated && location != null -> {
                    val decoded = rememberDecodedMotion(key, media, imageSession, onDecodedMotion)
                    ViewerAnimatedWebPPlayer(
                        sourceKey = post.id.source, location = location,
                        contentDescription = description,
                        modifier = Modifier.fillMaxSize(), mediaModifier = mediaModifier,
                        controls = controls, events = events,
                        onLoading = { state.loading = true }, onError = onError,
                        onSuccess = { decoded(it); onReady() },
                        onStill = { imageSession.stills += media; events.onDecodedStill() },
                    )
                }
                model != null -> {
                    val decoded = rememberDecodedMotion(key, media, imageSession, onDecodedMotion)
                    AsyncImage(
                        model = model, contentDescription = description,
                        modifier = Modifier.fillMaxSize().then(mediaModifier), contentScale = ContentScale.Fit,
                        onLoading = { state.loading = true },
                        onSuccess = {
                            painted.value = it.result.memoryCacheKey
                            decoded(it.result.drawable)
                            onPainted?.invoke(it.painter.intrinsicSize)
                            onReady()
                        },
                        onError = { onError(it.result.throwable) },
                    )
                    if (state.loading && !state.visible) CircularProgressIndicator(spinnerModifier)
                }
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(post.id.source.displayName(), style = MaterialTheme.typography.titleLarge)
                    Text(post.id.sourcePostId, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    post.canonicalTags.firstOrNull()?.let { AssistChip(onClick = {}, label = { Text("#$it") }) }
                }
            }
        }
    }
}

@Composable
private fun rememberDecodedMotion(
    key: ViewerMediaKey, media: ImageRef, session: ViewerImageSession, onDecodedMotion: (Boolean?) -> Unit,
): (Drawable) -> Unit {
    var moves by remember(key.toString()) { mutableStateOf<Boolean?>(null) }
    val report by rememberUpdatedState(onDecodedMotion)
    DisposableEffect(moves) {
        report(moves)
        onDispose { report(null) }
    }
    return {
        moves = it is Animatable
        if (it.intrinsicWidth > 0 && it.intrinsicHeight > 0) {
            session.record(media, ViewerPageShape(it.intrinsicWidth.toFloat() / it.intrinsicHeight, it is Animatable))
        }
    }
}

private class ViewerImageState {
    var index by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var visible by mutableStateOf(false)

    fun ready(location: String?, session: ViewerImageSession, events: ViewerRendererEvents) {
        loading = false
        visible = true
        location?.let { session.loadedLocations += it }
        events.onReady()
    }

    fun failed(
        error: Throwable, post: Post, media: ImageRef, key: ViewerMediaKey, candidate: MediaDeliveryCandidate?, count: Int,
        session: ViewerImageSession, onRecovery: ((Post, ImageRef) -> Unit)?, events: ViewerRendererEvents,
    ) {
        val recoveryKey = "${post.id.source.id}:${post.id.sourcePostId}:${key.mediaIndex}:${candidate?.location}"
        if (candidate != null && onRecovery != null && isHttpNotFound(error) && session.recoveryRequests.add(recoveryKey)) {
            onRecovery(post, candidate.ref.copy(url = candidate.location))
        }
        loading = false
        if (!visible && index < count - 1) index += 1
        else if (!visible) {
            com.theoriacodex.domain.diagnostics.Diagnostics.report("viewer-image", "${post.id.source.id} image failed to load", error)
            session.failedImages += media
            events.onError(error.message ?: "Could not load image")
        }
    }
}

@Composable
private fun ViewerImageUpgrade(
    candidates: List<MediaDeliveryCandidate>, state: ViewerImageState, source: SourceKey, session: ViewerImageSession, pageWidthPx: Int?,
) {
    val context = LocalContext.current
    LaunchedEffect(candidates, state.index, state.visible, source, pageWidthPx) {
        if (!state.visible) return@LaunchedEffect
        val next = candidates.getOrNull(state.index + 1) ?: return@LaunchedEffect
        if (next.activation != MediaDeliveryActivation.QUALITY_UPGRADE) return@LaunchedEffect
        val prepared = next.location in session.loadedLocations || runCatchingPreservingCancellation {
            context.imageLoader.execute(viewerRendererRequest(context, next.location, source, pageWidthPx)) is SuccessResult
        }.getOrDefault(false)
        if (prepared) { session.loadedLocations += next.location; state.index += 1 }
    }
}

private fun viewerRendererRequest(context: Context, location: String, source: SourceKey, pageWidthPx: Int?) =
    pageWidthPx?.let { buildViewerPageRequest(context, location, source, it) } ?: buildViewerImageRequest(context, location, source)
