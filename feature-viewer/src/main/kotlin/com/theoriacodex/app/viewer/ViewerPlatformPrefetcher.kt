package com.theoriacodex.app.viewer

import android.content.Context
import android.util.LruCache
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchRequest
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

fun viewerMediaPrefetcher(
    context: Context,
    ugoiraClient: PixivUgoiraClient? = null,
    videoQuality: () -> VideoQuality,
): ViewerMediaPrefetcher = PlatformViewerMediaPrefetcher(context, ugoiraClient, videoQuality)

private class PlatformViewerMediaPrefetcher(
    private val context: Context,
    private val ugoiraClient: PixivUgoiraClient?,
    private val videoQuality: () -> VideoQuality,
) : ViewerMediaPrefetcher {
    private val decoded = LruCache<String, MemoryCache.Key>(DECODED_KEYS_KEPT)

    override suspend fun prefetch(
        session: ViewerSessionIdentity,
        media: ViewerMediaState,
        request: ViewerPrefetchRequest,
        role: StateFlow<AdmissionRole>,
        hold: suspend () -> Unit,
    ): ViewerPrefetchResult = prefetchViewerMedia(
        context, media, videoQuality(),
        role = role,
        hold = hold,
        keepDecodedInMemory = request.distance <= VIEWER_MEMORY_PREFETCH_DISTANCE,
        warmsSharper = request.distance == VIEWER_NEXT_SWIPE_DISTANCE && !request.metered,
        ugoiraClient = ugoiraClient,
        pageWidthPx = request.pageWidthPx,
        streamLabel = request.streamLabel,
        metered = request.metered,
        onDecoded = { key -> media.displayLocation?.let { decoded.put(it, key) } },
    )

    override fun keepsDecoded(media: ViewerMediaState, request: ViewerPrefetchRequest): Boolean {
        val key = decoded[media.displayLocation ?: return true] ?: return true
        return context.imageLoader.memoryCache?.get(key) != null
    }
}

suspend fun prefetchViewerMedia(
    context: Context,
    media: ViewerMediaState,
    videoQuality: VideoQuality,
    keepDecodedInMemory: Boolean = true,
    ugoiraClient: PixivUgoiraClient? = null,
    pageWidthPx: Int? = null,
    streamLabel: String? = null,
    metered: Boolean = context.isMediaNetworkMetered(),
    role: StateFlow<AdmissionRole> = MutableStateFlow(AdmissionRole.NEXT_SWIPE),
    hold: suspend () -> Unit = {},
    admission: MediaAdmission = MediaAdmission.shared,
    warmsSharper: Boolean = false,
    onDecoded: (MemoryCache.Key) -> Unit = {},
): ViewerPrefetchResult {
    if (media.kind == ViewerMediaKind.UGOIRA) {
        if (ugoiraClient != null && !metered) {
            val ready = ugoiraClient.warmArchive(media.key.postId.sourcePostId, role, hold)
            return ViewerPrefetchResult(if (ready) ViewerPrefetchOutcome.WARMED else ViewerPrefetchOutcome.FAILED)
        }
        return admission.admitted(role) { prefetchViewerFile(context, media, videoQuality, metered, keepDecodedInMemory, pageWidthPx, streamLabel, role, hold) }
    }
    return prefetchViewerFile(context, media, videoQuality, metered, keepDecodedInMemory, pageWidthPx, streamLabel, role, hold, onDecoded).also { result ->
        if (warmsSharper && media.kind == ViewerMediaKind.IMAGE && result.outcome == ViewerPrefetchOutcome.WARMED) {
            viewerSharperRendition(media)?.let { context.warmImageFile(it, media.key.postId.source) }
        }
    }
}

private suspend fun prefetchViewerFile(
    context: Context,
    media: ViewerMediaState,
    videoQuality: VideoQuality,
    metered: Boolean,
    keepDecodedInMemory: Boolean,
    pageWidthPx: Int?,
    streamLabel: String?,
    role: StateFlow<AdmissionRole>,
    hold: suspend () -> Unit,
    onDecoded: (MemoryCache.Key) -> Unit = {},
): ViewerPrefetchResult {
    if (media.kind == ViewerMediaKind.VIDEO) {
        val playback = media.ref.viewerPlayback(media.key.postId.source, videoQuality, metered, streamLabel = streamLabel)
        return prefetchViewerVideoMedia(context, playback, maxBytes = VIEWER_VIDEO_PREFETCH_BYTES)
    }

    val location = media.displayLocation ?: return ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
    if (media.kind == ViewerMediaKind.GIF) return prefetchViewerGif(context, media, location, role, hold)
    if (media.kind == ViewerMediaKind.IMAGE) {
        viewerPrefetchThumbnailLocation(media.ref, location)?.let { thumbnail -> context.warmImageFile(thumbnail, media.key.postId.source) }
    }
    val request = viewerPrefetchImageRequest(context, media, location, keepDecodedInMemory, pageWidthPx)
    val result = context.imageLoader.execute(request) as? SuccessResult
        ?: return ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
    val decoded = keepDecodedInMemory && media.kind == ViewerMediaKind.IMAGE
    if (decoded) result.memoryCacheKey?.let(onDecoded)
    return ViewerPrefetchResult(
        ViewerPrefetchOutcome.WARMED, decoded = decoded, shape = if (decoded) result.drawable.pageShape() else null,
    )
}

private suspend fun Context.warmImageFile(location: String, source: SourceKey) {
    imageLoader.execute(MediaRequestFactory.imageRequest(this, location, source, crossfade = false).diskWarmOnly())
}

private suspend fun prefetchViewerGif(
    context: Context, media: ViewerMediaState, location: String, role: StateFlow<AdmissionRole>, hold: suspend () -> Unit,
): ViewerPrefetchResult {
    if (location.isRemoteGifLocation()) {
        return ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, warmRemoteViewerGif(context, media.key.postId.source, location, role, hold))
    }
    if (location.startsWith("content://", ignoreCase = true)) return ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
    return localFilePrefetch(location)
}

private suspend fun localFilePrefetch(location: String): ViewerPrefetchResult = withContext(Dispatchers.IO) {
    File(location).takeIf(File::isFile)?.length()?.takeIf { it > 0L }
        ?.let { bytes -> ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, bytesCached = bytes) }
        ?: ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
}

private fun viewerPrefetchImageRequest(
    context: Context, media: ViewerMediaState, location: String, keepDecodedInMemory: Boolean, pageWidthPx: Int?,
): ImageRequest {
    val source = media.key.postId.source
    val request = if (media.kind == ViewerMediaKind.IMAGE && pageWidthPx != null) {
        buildViewerPageRequest(context, location, source, pageWidthPx)
    } else {
        buildViewerImageRequest(context, location, source)
    }
    return when {
        keepDecodedInMemory -> request
        media.kind == ViewerMediaKind.IMAGE -> request.diskWarmOnly()
        else -> request.newBuilder().memoryCachePolicy(CachePolicy.READ_ONLY).build()
    }
}

private const val DISK_WARM_DECODE_PX = 64

private const val DECODED_KEYS_KEPT = 64

private const val PAGE_THUMBNAIL_WARM_PARALLELISM = 8

private fun ImageRequest.diskWarmOnly() = newBuilder()
    .memoryCachePolicy(CachePolicy.READ_ONLY)
    .size(DISK_WARM_DECODE_PX)
    .precision(Precision.INEXACT)
    .build()

internal suspend fun warmViewerPageThumbnails(context: Context, source: SourceKey, items: List<ViewerMediaOverviewItem>, fromPage: Int) {
    val urls = items
        .filter { it.thumbnailLocation != null && it.thumbnailLocation != it.posterLocation }
        .sortedBy { abs(it.mediaIndex - fromPage) }
        .mapNotNull { it.thumbnailLocation }
    val slots = Semaphore(PAGE_THUMBNAIL_WARM_PARALLELISM)
    coroutineScope {
        for (url in urls) {
            launch {
                slots.withPermit {
                    context.warmImageFile(url, source)
                }
            }
        }
    }
}

private suspend fun prefetchViewerVideoMedia(
    context: Context,
    playback: VideoPlaybackRequest?,
    maxBytes: Long,
): ViewerPrefetchResult {
    if (playback == null) return ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
    if (playback.usesSharedCache()) return context.videoPlaybackInfrastructure().prefetch(playback, maxBytes)
    val location = playback.location
    if (!playback.readsAheadFreely() || !playback.cache || location.startsWith("content://", true)) {
        context.warmVideoConnection(playback)
        return ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
    }
    return localFilePrefetch(location)
}
