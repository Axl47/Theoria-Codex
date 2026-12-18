package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Movie
import android.util.Log
import androidx.core.net.toUri
import com.theoriacodex.app.media.spool.isTrickledDownload
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

@Suppress("DEPRECATION")
internal suspend fun loadViewerGif(
    context: Context,
    sourceKey: SourceKey,
    locations: List<String>,
    current: Flow<Boolean>,
    start: MediaStart?,
    display: ViewerGifRecord,
    publish: (ViewerGifLoad) -> Unit,
) {
    var movie: ViewerGifDecoded<Movie>? = null
    val spent = mutableSetOf<String>()
    for (attempt in 1..GIF_MOVIE_LOAD_ATTEMPTS) {
        movie = loadFirstGifMovie(context, sourceKey, locations, attempt, current, start, display, spent) { gif ->
            publish(gif?.let(ViewerGifLoad::Streaming) ?: ViewerGifLoad.Loading)
        }
        if (movie != null || spent.containsAll(locations)) break
        if (attempt < GIF_MOVIE_LOAD_ATTEMPTS) delay(GIF_MOVIE_RETRY_DELAY_MS)
    }
    publish(movie?.let(ViewerGifLoad::Decoded) ?: ViewerGifLoad.Undecoded)
}

@Suppress("DEPRECATION")
internal suspend fun loadFirstGifMovie(
    context: Context,
    sourceKey: SourceKey,
    locations: List<String>,
    attempt: Int,
    current: Flow<Boolean>,
    start: MediaStart?,
    display: ViewerGifRecord,
    spent: MutableSet<String>,
    show: (StreamedViewerGif?) -> Unit,
): ViewerGifDecoded<Movie>? {
    locations.forEachIndexed { index, location ->
        if (location in spent) return@forEachIndexed
        val result = runCatchingPreservingCancellation {
            loadGifMovie(context, location, sourceKey, current, start, display, show)
        }
        val outcome = result.getOrNull()
        if (outcome is GifCandidate.Decoded) return outcome.movie
        val missed = outcome as? GifCandidate.Missed
        if (missed?.rejected == true || result.exceptionOrNull()?.isTrickledDownload() == true) spent += location
        val reason = missed?.reason ?: result.exceptionOrNull()?.javaClass?.simpleName ?: "unknown"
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
): GifCandidate = withContext(Dispatchers.IO) {
    if (location.isRemoteGifLocation()) {
        val decoded = loadStreamedViewerGif(context, location, sourceKey, current, start, display, show)
        return@withContext decoded?.let { GifCandidate.Decoded(it) } ?: GifCandidate.Missed("Movie decoder rejected the GIF", rejected = true)
    }
    val bytes = when (val read = loadGifBytes(context, location)) {
        is GifBytes.Read -> read.bytes
        is GifBytes.Missed -> return@withContext GifCandidate.Missed(read.reason, read.rejected)
    }
    val movie = Movie.decodeByteArray(bytes, 0, bytes.size)
        ?: return@withContext GifCandidate.Missed("Movie decoder rejected ${bytes.size} bytes", rejected = true)
    start?.apply { attempt(MediaStartPath.CACHE); decoder = MediaDecoder.MOVIE; loaded() }
    GifCandidate.Decoded(ViewerGifDecoded.local(movie))
}

private fun String.isRemoteGifLocation(): Boolean =
    startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)

private fun loadGifBytes(context: Context, location: String): GifBytes {
    val isContent = location.startsWith("content://", ignoreCase = true)
    return try {
        val bytes = if (isContent) {
            context.contentResolver.openAssetFileDescriptor(location.toUri(), "r")?.use { file ->
                file.createInputStream().use { readViewerGifWithinLimits(it, file.length) }
            }
        } else {
            File(location).takeIf(File::isFile)?.let(::readViewerGifWithinLimits)
        }
        bytes?.let(GifBytes::Read) ?: GifBytes.Missed(if (isContent) "content unavailable" else "local file unavailable", rejected = false)
    } catch (failure: GifDecodeException) {
        GifBytes.Missed(failure.message.orEmpty(), rejected = true)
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
internal sealed interface ViewerGifLoad {
    data object Loading : ViewerGifLoad
    class Streaming(val gif: StreamedViewerGif) : ViewerGifLoad
    class Decoded(val movie: ViewerGifDecoded<Movie>) : ViewerGifLoad
    data object Undecoded : ViewerGifLoad
}

@Suppress("DEPRECATION")
private sealed interface GifCandidate {
    class Decoded(val movie: ViewerGifDecoded<Movie>) : GifCandidate
    class Missed(val reason: String, val rejected: Boolean) : GifCandidate
}

private sealed interface GifBytes {
    class Read(val bytes: ByteArray) : GifBytes
    class Missed(val reason: String, val rejected: Boolean) : GifBytes
}

internal const val GIF_FALLBACK_DURATION_MS = 1000L
internal const val GIF_MOVIE_LOAD_ATTEMPTS = 2
private const val GIF_MOVIE_RETRY_DELAY_MS = 750L
internal const val GIF_LOG_TAG = "TheoriaGifPlayer"
