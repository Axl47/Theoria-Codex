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
import kotlinx.coroutines.flow.mapNotNull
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
