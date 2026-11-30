@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.SourceKey
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ViewerGifPoster(
    val start: MediaStart?,
    private val render: (ByteArray) -> ImageBitmap? = ::renderFirstGifFrame,
    private val publish: suspend (() -> Unit) -> Unit = { block -> withContext(Dispatchers.Main) { block() } },
) {
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set

    private var shownDigest: ByteArray? = null

    suspend fun offer(prefix: ByteArray) {
        val digest = MessageDigest.getInstance("SHA-256").digest(prefix)
        if (shownDigest?.contentEquals(digest) == true) return
        val bitmap = render(prefix) ?: return
        shownDigest = digest
        publish {
            frame = bitmap
            start?.firstFrame(fromPrefix = true)
        }
    }

    fun release() {
        frame = null
    }
}

internal suspend fun loadStreamedGifMovie(
    context: Context,
    location: String,
    source: SourceKey,
    current: Flow<Boolean>,
    poster: ViewerGifPoster,
): Movie? = openViewerGifStream(context, source, location) { stream ->
    poster.start?.let { start -> if (start.path == null) start.path = stream.path }
    coroutineScope {
        val follow = launch(start = CoroutineStart.UNDISPATCHED) { followCurrentPage(stream, current, poster.start) }
        val paint = launch(Dispatchers.Default) { runCatchingPreservingCancellation { stream.firstFramePrefixes().collect(poster::offer) } }
        try {
            val playable = stream.awaitPlayable()
            withContext(Dispatchers.IO) {
                val bytes = playable.file.readBytes()
                Movie.decodeByteArray(bytes, 0, bytes.size)
            }
        } finally {
            paint.cancel()
            follow.cancel()
        }
    }
}

private suspend fun followCurrentPage(stream: ViewerGifStream, current: Flow<Boolean>, start: MediaStart?) {
    var wasCurrent: Boolean? = null
    current.collect { now ->
        when {
            wasCurrent == null -> if (start?.promoted == null) start?.promoted = false
            now && wasCurrent == false && !stream.complete -> start?.promoted = true
        }
        wasCurrent = now
        stream.foreground = now
    }
}

private fun renderFirstGifFrame(prefix: ByteArray): ImageBitmap? {
    val movie = Movie.decodeByteArray(prefix, 0, prefix.size) ?: return null
    if (movie.width() <= 0 || movie.height() <= 0) return null
    val bitmap = Bitmap.createBitmap(movie.width(), movie.height(), Bitmap.Config.ARGB_8888)
    movie.setTime(0)
    movie.draw(Canvas(bitmap), 0f, 0f)
    return bitmap.asImageBitmap()
}
