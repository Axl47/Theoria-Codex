package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Movie
import android.util.Log
import androidx.core.net.toUri
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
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
        ?: return@withContext GifMovieLoadResult(failure = bytesResult.failure ?: "media unavailable")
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

private fun loadGifBytes(context: Context, location: String): GifBytesLoadResult = when {
    location.startsWith("content://", ignoreCase = true) -> {
        val bytes = context.contentResolver.openInputStream(location.toUri())?.use(InputStream::readBoundedGifBytes)
        GifBytesLoadResult(bytes = bytes, failure = if (bytes == null) "content unavailable" else null)
    }
    else -> loadLocalGifBytes(location)
}

private fun loadLocalGifBytes(location: String): GifBytesLoadResult {
    val file = File(location)
    return if (file.exists()) {
        GifBytesLoadResult(bytes = file.inputStream().use(InputStream::readBoundedGifBytes))
    } else {
        GifBytesLoadResult(failure = "local file unavailable")
    }
}

private fun InputStream.readBoundedGifBytes(): ByteArray {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(GIF_READ_CHUNK_BYTES)
    var totalBytes = 0L
    while (true) {
        val read = read(chunk)
        if (read == -1) return output.toByteArray()
        totalBytes += read
        if (totalBytes > MAX_VIEWER_GIF_BYTES) {
            throw IOException("GIF exceeded the $MAX_VIEWER_GIF_BYTES-byte playback limit")
        }
        output.write(chunk, 0, read)
    }
}

internal fun gifLocationLabel(location: String): String {
    val uri = location.toUri()
    return if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
        "${uri.scheme}://${uri.host ?: "unknown-host"}"
    } else {
        uri.scheme ?: "local-file"
    }
}

@Suppress("DEPRECATION")
internal data class GifMovieLoadResult(val movie: ViewerGifDecoded<Movie>? = null, val failure: String? = null, val rejected: Boolean = false)

private data class GifBytesLoadResult(val bytes: ByteArray? = null, val failure: String? = null)

internal const val GIF_FALLBACK_DURATION_MS = 1000L
internal const val GIF_MOVIE_LOAD_ATTEMPTS = 2
internal const val GIF_MOVIE_RETRY_DELAY_MS = 750L
internal const val GIF_LOG_TAG = "TheoriaGifPlayer"
private const val GIF_READ_CHUNK_BYTES = 8 * 1024
