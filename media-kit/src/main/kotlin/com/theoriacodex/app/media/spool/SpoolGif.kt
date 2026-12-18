package com.theoriacodex.app.media.spool

import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.PreparedGifFiles
import com.theoriacodex.app.media.sharedPreparedGifFiles
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal class PreparedGifFile(val file: File, val playsFromFile: Boolean)

internal suspend fun SpoolLease.prepareGif(file: File, preparedFiles: PreparedGifFiles = sharedPreparedGifFiles): Boolean =
    runInterruptible(Dispatchers.IO) { preparedFiles.prepare(file, entry.final.parentFile) }

internal suspend fun SpoolLease.awaitPreparedGif(preparedFiles: PreparedGifFiles = sharedPreparedGifFiles): PreparedGifFile {
    val file = awaitComplete()
    return PreparedGifFile(file, prepareGif(file, preparedFiles))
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
