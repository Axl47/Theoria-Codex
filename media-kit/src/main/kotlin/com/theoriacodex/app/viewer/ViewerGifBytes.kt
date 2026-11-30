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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun viewerGifPageRole(current: Boolean): AdmissionRole = if (current) AdmissionRole.ACTIVE else AdmissionRole.NEXT_SWIPE

suspend fun loadRemoteViewerGifBytes(context: Context, source: SourceKey, location: String, current: Flow<Boolean>): ByteArray =
    followingRole(context, source, location, current.map(::viewerGifPageRole), hold = {}) { file -> file.readBytes() }

suspend fun warmRemoteViewerGif(
    context: Context,
    source: SourceKey,
    location: String,
    role: Flow<AdmissionRole>,
    hold: suspend () -> Unit = {},
): Long = followingRole(context, source, location, role, hold, File::length)

private suspend fun <T> followingRole(
    context: Context,
    source: SourceKey,
    location: String,
    role: Flow<AdmissionRole>,
    hold: suspend () -> Unit,
    read: (File) -> T,
): T = coroutineScope {
    val roles = role.stateIn(this)
    openViewerGif(context, source, location, roles.value, hold) { lease ->
        val follow = launch { roles.collect { lease.role = it } }
        read(completeViewerGif(lease)).also { follow.cancel() }
    }.also { coroutineContext.cancelChildren() }
}

suspend fun markCurrentViewerGifs(context: Context, source: SourceKey, locations: List<String>) =
    viewerSpool(context).markCurrent(locations.map { location -> gifRequest(source, location).key })

suspend fun cachedViewerGifLocation(context: Context, source: SourceKey, location: String): String =
    viewerSpool(context).completedFile(gifRequest(source, location).key)?.path ?: location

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
    if (legacyCacheCleared.compareAndSet(false, true)) {
        withContext(Dispatchers.IO) { File(context.cacheDir, "viewer-gif-bytes").deleteRecursively() }
    }
    val request = gifRequest(source, location)
    val seed = { file: File -> copyCachedMediaBytes(context, source, request.url, file, MAX_VIEWER_GIF_BYTES) }
    return viewerSpool(context).open(request, role, seed, hold, block)
}

private suspend fun completeViewerGif(lease: SpoolLease): File =
    withTimeoutOrNull(GIF_DOWNLOAD_TIMEOUT_MS) { lease.awaitComplete() } ?: throw IOException("GIF download timed out")

private fun gifRequest(source: SourceKey, location: String): SpoolRequest =
    SpoolRequest(normalizeMediaUrl(source, location) ?: location, source.requestHeaders())

internal fun viewerSpool(context: Context): MediaSpool = synchronized(spools) {
    val directory = File(context.cacheDir, "media-spool")
    spools.getOrPut(directory) {
        MediaSpool(directory, context.appHttpClients.downloads, SpoolPolicy(maxBytes = MAX_VIEWER_GIF_BYTES))
    }.also {
        while (spools.size > MAX_SPOOLS) spools.remove(spools.keys.first())
    }
}

private val spools = linkedMapOf<File, MediaSpool>()
private val legacyCacheCleared = AtomicBoolean(false)
const val MAX_VIEWER_GIF_BYTES = 64L * 1024L * 1024L
private const val GIF_DOWNLOAD_TIMEOUT_MS = 120_000L
private const val MAX_SPOOLS = 4
