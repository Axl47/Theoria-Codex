package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Movie
import android.util.Log
import androidx.core.net.toUri
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

@Suppress("DEPRECATION")
internal suspend fun loadFirstGifMovie(
    context: Context,
    sourceKey: SourceKey,
    locations: List<String>,
    attempt: Int,
    current: Flow<Boolean>,
    start: MediaStart?,
    display: ViewerGifRecord,
    rejected: MutableSet<String>,
    show: (StreamedViewerGif?) -> Unit,
): GifMovieLoadResult? {
    locations.forEachIndexed { index, location ->
        if (location in rejected) return@forEachIndexed
        val result = runCatchingPreservingCancellation {
            loadGifMovie(context, location, sourceKey, current, start, display, show)
        }
        val outcome = result.getOrNull()
        if (outcome?.movie != null) return outcome
        if (outcome?.rejected == true) rejected += location
        val reason = outcome?.failure ?: result.exceptionOrNull()?.javaClass?.simpleName ?: "unknown"
        Log.w(
            GIF_LOG_TAG,
            "GIF movie load failed for source=$sourceKey attempt=$attempt " +
                "candidate=${index + 1}/${locations.size} at ${gifLocationLabel(location)}: $reason",
            result.exceptionOrNull(),
        )
    }
    return null
}

@Suppress("DEPRECATION")
private suspend fun loadGifMovie(
    context: Context,
    location: String,
    sourceKey: SourceKey,
    current: Flow<Boolean>,
    start: MediaStart?,
    display: ViewerGifRecord,
    show: (StreamedViewerGif?) -> Unit,
): GifMovieLoadResult = withContext(Dispatchers.IO) {
    if (location.isRemoteGifLocation()) {
        val decoded = loadStreamedViewerGif(context, location, sourceKey, current, start, display, show)
        return@withContext GifMovieLoadResult(movie = decoded, failure = if (decoded == null) "Movie decoder rejected the GIF" else null, rejected = decoded == null)
    }
    val bytesResult = loadGifBytes(context, location)
    val bytes = bytesResult.bytes
        ?: return@withContext GifMovieLoadResult(failure = bytesResult.failure ?: "media unavailable", rejected = bytesResult.rejected)
    val decoded = Movie.decodeByteArray(bytes, 0, bytes.size)
    if (decoded != null) start?.apply { attempt(MediaStartPath.CACHE); decoder = MediaDecoder.MOVIE }
    GifMovieLoadResult(
        movie = decoded?.let { ViewerGifDecoded.local(it) },
        failure = if (decoded == null) "Movie decoder rejected ${bytes.size} bytes" else null,
        rejected = decoded == null,
    )
}

private fun String.isRemoteGifLocation(): Boolean =
    startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)

private fun loadGifBytes(context: Context, location: String): GifBytesLoadResult {
    val isContent = location.startsWith("content://", ignoreCase = true)
    return try {
        val bytes = if (isContent) {
            context.contentResolver.openAssetFileDescriptor(location.toUri(), "r")?.use { file ->
                val size = file.length.takeIf { it >= 0 } ?: file.parcelFileDescriptor.statSize.takeIf { it >= 0 }
                file.createInputStream().use { readViewerGifWithinLimits(it, size) }
            }
        } else {
            File(location).takeIf(File::isFile)?.let { file -> file.inputStream().use { readViewerGifWithinLimits(it, file.length()) } }
        }
        bytes?.let { GifBytesLoadResult(bytes = it) } ?: GifBytesLoadResult(failure = if (isContent) "content unavailable" else "local file unavailable")
    } catch (failure: GifDecodeException) {
        GifBytesLoadResult(failure = failure.message, rejected = true)
    }
}

internal fun gifLocationLabel(location: String): String {
    val uri = location.toUri()
    return if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
        "${uri.scheme}://${uri.host ?: "unknown-host"}${if (uri.port == -1) "" else ":${uri.port}"}"
    } else {
        uri.scheme ?: "local-file"
    }
}

@Suppress("DEPRECATION")
internal data class GifMovieLoadResult(val movie: ViewerGifDecoded<Movie>? = null, val failure: String? = null, val rejected: Boolean = false)

private class GifBytesLoadResult(val bytes: ByteArray? = null, val failure: String? = null, val rejected: Boolean = false)

internal const val GIF_FALLBACK_DURATION_MS = 1000L
internal const val GIF_MOVIE_LOAD_ATTEMPTS = 2
internal const val GIF_MOVIE_RETRY_DELAY_MS = 750L
internal const val GIF_LOG_TAG = "TheoriaGifPlayer"
