package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.PreparedGifFiles
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifFirstFrameFinder
import com.theoriacodex.app.media.sharedPreparedGifFiles
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible

class PreparedGifFile internal constructor(val file: File, val playsFromFile: Boolean)

internal suspend fun SpoolLease.awaitPreparedGif(preparedFiles: PreparedGifFiles = sharedPreparedGifFiles): PreparedGifFile {
    val file = awaitComplete()
    val prepared = runInterruptible(Dispatchers.IO) { preparedFiles.prepare(file, entry.final.parentFile) }
    return PreparedGifFile(file, prepared)
}

internal fun SpoolLease.startPath(): MediaStartPath = when {
    view.outcome == SpoolOutcome.Complete -> MediaStartPath.CACHE
    view.contiguousPrefix > 0 || synchronized(entry.leases) { entry.leases.size } > 1 -> MediaStartPath.JOINED
    else -> MediaStartPath.NETWORK
}

internal fun SpoolLease.firstGifFramePrefixes(maxBytes: Int): Flow<ByteArray> = flow {
    var reader: FirstFrameReader? = null
    views.collect { view ->
        val current = reader?.takeIf { it.transferId == view.transferId } ?: FirstFrameReader(this@firstGifFramePrefixes, view.transferId, maxBytes)
        reader = current
        current.offer(view)?.let { prefix -> emit(prefix) }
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
