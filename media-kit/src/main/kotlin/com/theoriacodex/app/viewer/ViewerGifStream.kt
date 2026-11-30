package com.theoriacodex.app.viewer

import android.content.Context
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.spool.PreparedGifFile
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.awaitPreparedGif
import com.theoriacodex.app.media.spool.firstGifFramePrefixes
import com.theoriacodex.app.media.spool.startPath
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeoutOrNull

class ViewerGifStream internal constructor(private val lease: SpoolLease) {
    val path: MediaStartPath = lease.startPath()

    var foreground: Boolean
        get() = lease.foreground
        set(value) {
            lease.foreground = value
        }

    val complete: Boolean get() = lease.view.outcome == SpoolOutcome.Complete

    fun firstFramePrefixes(maxBytes: Int = VIEWER_GIF_FIRST_FRAME_MAX_BYTES): Flow<ByteArray> = lease.firstGifFramePrefixes(maxBytes)

    suspend fun awaitPlayable(): PreparedGifFile =
        withTimeoutOrNull(VIEWER_GIF_STREAM_TIMEOUT_MS) { lease.awaitPreparedGif() } ?: throw IOException("GIF download timed out")
}

suspend fun <T> openViewerGifStream(context: Context, source: SourceKey, location: String, block: suspend (ViewerGifStream) -> T): T =
    openViewerGif(context, source, location) { lease -> block(ViewerGifStream(lease)) }

const val VIEWER_GIF_FIRST_FRAME_MAX_BYTES = 16 * 1024 * 1024
private const val VIEWER_GIF_STREAM_TIMEOUT_MS = 120_000L
