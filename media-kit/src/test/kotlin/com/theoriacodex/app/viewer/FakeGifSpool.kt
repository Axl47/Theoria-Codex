package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.media.gif.GifLimits
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import java.io.IOException

internal class FakeSpool(private val bytes: ByteArray, transferId: Long = 1L) {
    var view = SpoolView(transferId, 0L, bytes.size.toLong(), null)
        private set
    var now = 0L
    var unreadable = false
    @Volatile var onRead: () -> Unit = {}

    fun arrive(prefix: Long, outcome: SpoolOutcome? = null) {
        view = view.copy(contiguousPrefix = prefix, outcome = outcome)
    }

    fun restart() {
        view = SpoolView(view.transferId + 1, 0L, bytes.size.toLong(), null)
    }

    fun gif(policy: MediaMotionStart, limits: GifLimits = GifLimits(), attempt: Long = 0L) =
        StreamedViewerGif(ViewerGifSource(attempt, view.transferId), { view }, ::read, policy, { now }, limits)

    private fun read(at: SpoolView, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        check(at.transferId == view.transferId) { "Read from transfer ${at.transferId} after ${view.transferId}" }
        onRead()
        if (unreadable) throw IOException("The spool file is gone")
        val count = minOf(length.toLong(), at.contiguousPrefix - position).toInt()
        if (count <= 0) return 0
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
}
