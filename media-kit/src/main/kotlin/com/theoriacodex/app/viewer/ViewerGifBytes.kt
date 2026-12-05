package com.theoriacodex.app.viewer

import android.content.Context
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.copyCachedMediaBytes
import com.theoriacodex.app.media.normalizeMediaUrl
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolPolicy
import com.theoriacodex.app.media.spool.SpoolRequest
import com.theoriacodex.app.network.appHttpClients
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun viewerGifPageRole(current: Boolean): AdmissionRole = if (current) AdmissionRole.ACTIVE else AdmissionRole.NEXT_SWIPE

suspend fun loadRemoteViewerGifBytes(context: Context, source: SourceKey, location: String, current: Flow<Boolean>): ByteArray =
    coroutineScope {
        val role = current.map(::viewerGifPageRole).stateIn(this)
        readRemoteViewerGif(context, source, location, role, hold = {}) { file -> file.readBytes() }.also { coroutineContext.cancelChildren() }
    }

suspend fun warmRemoteViewerGif(
    context: Context,
    source: SourceKey,
    location: String,
    role: StateFlow<AdmissionRole>,
    hold: suspend () -> Unit = {},
): Long = readRemoteViewerGif(context, source, location, role, hold, File::length)

internal suspend fun <T> readRemoteViewerGif(
    context: Context,
    source: SourceKey,
    location: String,
    role: StateFlow<AdmissionRole>,
    hold: suspend () -> Unit,
    read: (File) -> T,
): T {
    val request = gifRequest(source, location)
    return viewerSpool(context).open(request, role, gifSeed(context, source, request), hold) { lease ->
        val file = completeViewerGif(lease)
        withContext(Dispatchers.IO) { read(file) }
    }
}

suspend fun markCurrentViewerGifs(context: Context, source: SourceKey, locations: List<String>) =
    viewerSpool(context).markCurrent(locations.map { location -> gifRequest(source, location).key })

internal suspend fun clearViewerGifCache(context: Context) = viewerSpool(context).clear()

internal suspend fun viewerGifCacheBytes(context: Context): Long = viewerSpool(context).byteCount()

internal suspend fun <T> openViewerGif(
    context: Context,
    source: SourceKey,
    location: String,
    role: AdmissionRole,
    hold: suspend () -> Unit = {},
    block: suspend (SpoolLease) -> T,
): T {
    val request = gifRequest(source, location)
    return viewerSpool(context).open(request, role, gifSeed(context, source, request), hold, block)
}

private fun gifSeed(context: Context, source: SourceKey, request: SpoolRequest): (File) -> Boolean =
    { file -> copyCachedMediaBytes(context, source, request.url, file, MAX_VIEWER_GIF_BYTES) }

private suspend fun completeViewerGif(lease: SpoolLease): File =
    withTimeoutOrNull(GIF_DOWNLOAD_TIMEOUT_MS) { lease.awaitComplete() } ?: throw IOException("GIF download timed out")

private fun gifRequest(source: SourceKey, location: String): SpoolRequest =
    SpoolRequest(normalizeMediaUrl(source, location) ?: location, source.requestHeaders())

internal suspend fun viewerSpool(context: Context): MediaSpool = withContext(Dispatchers.IO) {
    val directory = File(context.cacheDir, "media-spool")
    synchronized(spools) {
        spools.getOrPut(directory) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope.launch { File(context.cacheDir, "viewer-gif-bytes").deleteRecursively() }
            MediaSpool(directory, context.appHttpClients.downloads, SpoolPolicy(maxBytes = MAX_VIEWER_GIF_BYTES), scope = scope)
        }.also {
            while (spools.size > MAX_SPOOLS) spools.remove(spools.keys.first())
        }
    }
}

private val spools = linkedMapOf<File, MediaSpool>()
const val MAX_VIEWER_GIF_BYTES = 64L * 1024L * 1024L
private const val GIF_DOWNLOAD_TIMEOUT_MS = 120_000L
private const val MAX_SPOOLS = 4
