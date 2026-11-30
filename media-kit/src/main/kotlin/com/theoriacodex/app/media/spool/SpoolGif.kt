package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.PreparedGifFiles
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifFirstFrameFinder
import com.theoriacodex.app.media.sharedPreparedGifFiles
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal class PreparedGifFile(val file: File, val playsFromFile: Boolean)

internal suspend fun SpoolLease.awaitPreparedGif(preparedFiles: PreparedGifFiles = sharedPreparedGifFiles): PreparedGifFile {
    val file = awaitComplete()
    val prepared = runInterruptible(Dispatchers.IO) { preparedFiles.prepare(file, entry.final.parentFile) }
    return PreparedGifFile(file, prepared)
}

internal suspend fun <T> SpoolLease.timingFirstBytes(start: MediaStart?, block: suspend () -> T): T = coroutineScope {
    val watch = if (start != null && origin == SpoolOrigin.STARTED) {
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            views.first { it.contiguousPrefix > 0 }
            start.transferStarted(startPath(), protocol = null)
        }
    } else {
        null
    }
    try {
        block().also { if (view.contiguousPrefix > 0) watch?.join() }
    } finally {
        watch?.cancel()
    }
}

internal fun SpoolLease.startPath(): MediaStartPath = when (origin) {
    SpoolOrigin.COMPLETE -> MediaStartPath.CACHE
    SpoolOrigin.JOINED -> MediaStartPath.JOINED
    SpoolOrigin.STARTED -> MediaStartPath.NETWORK
}

internal fun SpoolLease.firstGifFramePrefixes(maxBytes: Int): Flow<ByteArray> = firstGifFrameSteps(maxBytes).mapNotNull { it.prefix }

internal class FirstFrameStep(val view: SpoolView, val prefix: ByteArray?)

internal fun SpoolLease.firstGifFrameSteps(maxBytes: Int): Flow<FirstFrameStep> = flow {
    var reader: FirstFrameReader? = null
    views.collect { view ->
        val current = reader?.takeIf { it.transferId == view.transferId } ?: FirstFrameReader(this@firstGifFrameSteps, view.transferId, maxBytes)
        reader = current
        emit(FirstFrameStep(view, current.offer(view)))
    }
}.flowOn(Dispatchers.IO)

private class FirstFrameReader(private val lease: SpoolLease, val transferId: Long, maxBytes: Int) {
    private var latest: SpoolView? = null
    private var settled = false
    private val finder = GifFirstFrameFinder({ position, buffer, offset, length ->
        lease.read(checkNotNull(latest), position, buffer, offset, length)
    }, maxBytes)

    fun offer(view: SpoolView): ByteArray? {
        if (settled) return null
        latest = view
        return try {
            finder.advance(view.contiguousPrefix)?.also { settled = true }
        } catch (_: IOException) {
            settled = true
            null
        } catch (_: GifDecodeException) {
            settled = true
            null
        }
    }
}
