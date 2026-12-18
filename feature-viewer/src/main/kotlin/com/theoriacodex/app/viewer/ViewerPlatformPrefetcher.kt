package com.theoriacodex.app.viewer

import android.content.Context
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import com.theoriacodex.app.media.MediaRequestFactory
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.viewer.state.ViewerMediaKind
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

fun viewerMediaPrefetcher(
    context: Context,
    ugoiraClient: PixivUgoiraClient? = null,
    videoQuality: () -> VideoQuality,
) = ViewerMediaPrefetcher { _, media, request, role, hold ->
    prefetchViewerMedia(
        context, media, videoQuality(),
        role = role,
        hold = hold,
        keepDecodedInMemory = request.distance <= VIEWER_MEMORY_PREFETCH_DISTANCE,
        ugoiraClient = ugoiraClient,
        pageWidthPx = request.pageWidthPx,
        streamLabel = request.streamLabel,
        metered = request.metered,
    )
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
): ViewerPrefetchResult {
    if (media.kind == ViewerMediaKind.UGOIRA) {
        if (ugoiraClient != null && !metered) {
            val ready = ugoiraClient.warmArchive(media.key.postId.sourcePostId, role, hold)
            return ViewerPrefetchResult(if (ready) ViewerPrefetchOutcome.WARMED else ViewerPrefetchOutcome.FAILED)
        }
        return admission.admitted(role) { prefetchViewerFile(context, media, videoQuality, metered, keepDecodedInMemory, pageWidthPx, streamLabel, role, hold) }
    }
    return prefetchViewerFile(context, media, videoQuality, metered, keepDecodedInMemory, pageWidthPx, streamLabel, role, hold)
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
): ViewerPrefetchResult {
    if (media.kind == ViewerMediaKind.VIDEO) {
        val playback = media.ref.viewerPlayback(media.key.postId.source, videoQuality, metered, streamLabel = streamLabel)
        return prefetchViewerVideoMedia(context, playback, maxBytes = VIEWER_VIDEO_PREFETCH_BYTES)
    }

    val location = media.displayLocation
        ?: media.ref.localPath
        ?: media.ref.url
        ?: return ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
    if (media.kind == ViewerMediaKind.GIF) return prefetchViewerGif(context, media, location, role, hold)
    if (media.kind == ViewerMediaKind.IMAGE) {
        viewerPrefetchThumbnailLocation(media.ref, location)?.let { thumbnail ->
            context.imageLoader.execute(
                MediaRequestFactory.imageRequest(context, thumbnail, media.key.postId.source, crossfade = false).diskWarmOnly(),
            )
        }
    }
    val request = viewerPrefetchImageRequest(context, media, location, keepDecodedInMemory, pageWidthPx)
    return if (context.imageLoader.execute(request) is SuccessResult) {
        ViewerPrefetchResult(
            ViewerPrefetchOutcome.WARMED,
            decoded = keepDecodedInMemory && media.kind == ViewerMediaKind.IMAGE,
        )
    } else {
        ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
    }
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
                    context.imageLoader.execute(MediaRequestFactory.imageRequest(context, url, source, crossfade = false).diskWarmOnly())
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
