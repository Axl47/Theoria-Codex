package com.theoriacodex.app.viewer

import coil.decode.DataSource
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import java.util.concurrent.atomic.AtomicLong

data class ViewerGifSource(val attempt: Long, val transferId: Long) {
    companion object {
        private val attempts = AtomicLong(0L)

        internal fun nextAttempt(): Long = attempts.incrementAndGet()

        internal fun local(): ViewerGifSource = ViewerGifSource(nextAttempt(), LOCAL_TRANSFER)

        internal const val LOCAL_TRANSFER = 0L
    }
}

class ViewerGifDecoded<T : Any> internal constructor(val value: T, val source: ViewerGifSource) {
    val lane = ViewerGifLane()

    companion object {
        fun <T : Any> local(value: T): ViewerGifDecoded<T> = ViewerGifDecoded(value, ViewerGifSource.local())
    }
}

sealed interface ViewerGifOwner {
    data class Decoder(val source: ViewerGifSource, val kind: MediaDecoder) : ViewerGifOwner
    data class Fallback(val location: String, val restartRequest: Long) : ViewerGifOwner
}

val StreamedViewerGif.owner: ViewerGifOwner get() = ViewerGifOwner.Decoder(source, MediaDecoder.STREAMING)

val ViewerGifDecoded<*>.owner: ViewerGifOwner get() = ViewerGifOwner.Decoder(source, MediaDecoder.MOVIE)

fun interface ViewerGifWriter {
    fun publish(index: Int, partial: Boolean): Boolean
}

class ViewerGifRecord(private val start: MediaStart?) {
    private data class Writer(val source: ViewerGifSource, val decoder: MediaDecoder)

    private val lastIndex = HashMap<Writer, Int>()
    private val retiredSources = HashSet<ViewerGifSource>()
    private val retiredAttempts = HashSet<Long>()
    private val retiredWriters = HashSet<Writer>()
    private var framed = false
    private var fallback = false

    fun streamedWriter(source: ViewerGifSource): ViewerGifWriter = writer(Writer(source, MediaDecoder.STREAMING))

    fun movieWriter(source: ViewerGifSource): ViewerGifWriter = writer(Writer(source, MediaDecoder.MOVIE))

    @Synchronized
    fun fallbackShown(dataSource: DataSource) {
        fallback = true
        start?.apply {
            decoder = MediaDecoder.COIL
            loadedThrough(if (dataSource == DataSource.NETWORK) MediaStartPath.NETWORK else MediaStartPath.CACHE)
            firstFrame()
            firstMotionUnmeasured()
        }
    }

    @Synchronized
    internal fun streaming() {
        start?.streamRejection = null
    }

    @Synchronized
    internal fun shownFrame(source: ViewerGifSource): Int? = lastIndex[Writer(source, MediaDecoder.STREAMING)]

    @Synchronized
    internal fun rejected(source: ViewerGifSource) {
        start?.streamRejection = if (shownFrame(source) != null) MediaStreamRejection.AFTER_FIRST_FRAME else MediaStreamRejection.BEFORE_FIRST_FRAME
        retiredWriters += Writer(source, MediaDecoder.STREAMING)
    }

    @Synchronized
    internal fun retire(source: ViewerGifSource) {
        retiredSources += source
    }

    @Synchronized
    internal fun retireAttempt(attempt: Long) {
        retiredAttempts += attempt
    }

    private fun writer(writer: Writer) = ViewerGifWriter { index, partial -> write(writer, index, partial) }

    @Synchronized
    private fun write(writer: Writer, index: Int, partial: Boolean): Boolean {
        if (!live(writer)) return false
        val previous = lastIndex.put(writer, index)
        when {
            !framed -> {
                framed = true
                start?.firstFrame(fromPrefix = partial)
            }
            previous != null && previous != index -> start?.firstMotion()
        }
        return true
    }

    private fun live(writer: Writer): Boolean = !fallback && writer.source !in retiredSources &&
        writer.source.attempt !in retiredAttempts && writer !in retiredWriters
}
