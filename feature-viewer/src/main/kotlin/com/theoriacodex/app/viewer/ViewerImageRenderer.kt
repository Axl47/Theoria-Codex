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
import com.theoriacodex.app.viewer.state.ViewerPageShape
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlin.math.roundToInt

internal class ViewerImageSession {
    val loadedLocations = mutableSetOf<String>()
    val recoveryRequests = mutableSetOf<String>()
    val stills = mutableStateSetOf<ImageRef>()

    fun isAnimated(kind: ViewerMediaKind, media: ImageRef): Boolean = kind.animated && media !in stills

    fun recoverOnce(post: Post, mediaIndex: Int, failed: ImageRef, recover: (Post, ImageRef) -> Unit) {
        if (recoveryRequests.add("${post.id.source.id}:${post.id.sourcePostId}:$mediaIndex:${failed.url}")) recover(post, failed)
    }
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
    onPainted: ((Size, SuccessResult) -> Unit)? = null,
    onDecodedMotion: (Boolean?) -> Unit = {},
    spinnerModifier: Modifier = Modifier,
    fillWidth: Boolean = false,
    awaitsVideo: Boolean = false,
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
    val previewFallback = candidate?.previewFallback == true
    val onReady = rememberReadyReport(state, generation, location) { state.ready(location, imageSession, events, previewFallback) }
    val onError = { error: Throwable -> state.failed(error, post, key, candidate, candidates.size, imageSession, onImageRecovery, events) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (!state.visible) ViewerLoadingPreview(post, media, mediaModifier)
        key(generation) {
            when {
                animated && location != null -> {
                    val decoded = rememberDecodedMotion(key, events, onDecodedMotion)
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
                    val decoded = rememberDecodedMotion(key, events, onDecodedMotion)
                    AsyncImage(
                        model = model, contentDescription = description,
                        modifier = Modifier.fillMaxSize().then(mediaModifier), contentScale = pageScale(fillWidth, previewFallback),
                        onLoading = { state.loading = true },
                        onSuccess = {
                            painted.value = it.result.memoryCacheKey
                            decoded(it.result.drawable)
                            onPainted.takeUnless { previewFallback }?.invoke(it.painter.intrinsicSize, it.result)
                            onReady()
                        },
                        onError = { onError(it.result.throwable) },
                    )
                    if (state.spins(awaitsVideo)) CircularProgressIndicator(spinnerModifier)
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

private fun pageScale(fillWidth: Boolean, previewFallback: Boolean) =
    if (fillWidth && !previewFallback) ContentScale.FillBounds else ContentScale.Fit

@Composable
private fun rememberReadyReport(state: ViewerImageState, generation: Long, location: String?, onReady: () -> Unit): () -> Unit {
    var painted by remember(generation) { mutableStateOf<String?>(null) }
    val report = {
        painted = location
        onReady()
    }
    LaunchedEffect(state) { if (!state.visible && location != null && location == painted) report() }
    return report
}

@Composable
private fun rememberDecodedMotion(
    key: ViewerMediaKey, events: ViewerRendererEvents, onDecodedMotion: (Boolean?) -> Unit,
): (Drawable) -> Unit {
    var moves by remember(key.toString()) { mutableStateOf<Boolean?>(null) }
    val report by rememberUpdatedState(onDecodedMotion)
    DisposableEffect(moves) {
        report(moves)
        onDispose { report(null) }
    }
    return {
        moves = it is Animatable
        it.pageShape()?.let { shape -> events.onDecodedShape(shape.aspectRatio, shape.moves) }
    }
}

internal fun Drawable.pageShape(): ViewerPageShape? {
    if (intrinsicWidth <= 0 || intrinsicHeight <= 0) return null
    return ViewerPageShape((intrinsicWidth * 1000f / intrinsicHeight).roundToInt().coerceAtLeast(1) / 1000f, this is Animatable)
}

private class ViewerImageState {
    var index by mutableIntStateOf(0)
    var loading by mutableStateOf(false)
    var visible by mutableStateOf(false)

    fun spins(awaitsVideo: Boolean) = if (visible) awaitsVideo else loading

    fun ready(location: String?, session: ViewerImageSession, events: ViewerRendererEvents, previewFallback: Boolean) {
        loading = false
        visible = true
        location?.let { session.loadedLocations += it }
        if (previewFallback) events.onPreviewFallbackReady() else events.onReady()
    }

    fun failed(
        error: Throwable, post: Post, key: ViewerMediaKey, candidate: MediaDeliveryCandidate?, count: Int,
        session: ViewerImageSession, onRecovery: ((Post, ImageRef) -> Unit)?, events: ViewerRendererEvents,
    ) {
        if (candidate != null && onRecovery != null && isHttpNotFound(error)) {
            session.recoverOnce(post, key.mediaIndex, candidate.ref.copy(url = candidate.location), onRecovery)
        }
        loading = false
        if (!visible && index < count - 1) index += 1
        else if (!visible) {
            com.theoriacodex.domain.diagnostics.Diagnostics.report("viewer-image", "${post.id.source.id} image failed to load", error)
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
