package com.theoriacodex.app.viewer

import coil.decode.DataSource
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class ViewerGifSource(val attempt: Long, val transferId: Long)

class ViewerGifDecoded<T : Any> internal constructor(val value: T, val source: ViewerGifSource)

internal class ViewerGifShown<F : Any>(val source: ViewerGifSource, val frame: F?, val index: Int?)

fun interface ViewerGifWriter<F : Any> {
    fun publish(frame: F, index: Int, partial: Boolean)
}

class ViewerGifRecord<F : Any>(private val start: MediaStart?) {
    private data class Writer(val source: ViewerGifSource, val decoder: MediaDecoder)

    private val shown = MutableStateFlow<ViewerGifShown<F>?>(null)
    private val lastIndex = HashMap<Writer, Int>()
    private val retiredSources = HashSet<ViewerGifSource>()
    private val retiredAttempts = HashSet<Long>()
    private val retiredWriters = HashSet<Writer>()
    private val held = HashMap<ViewerGifSource, Int>()
    private var framed = false
    private var fallback = false

    internal val latest: StateFlow<ViewerGifShown<F>?> = shown

    fun streamedWriter(source: ViewerGifSource): ViewerGifWriter<F> = writer(Writer(source, MediaDecoder.STREAMING))

    fun movieWriter(source: ViewerGifSource): ViewerGifWriter<F> = writer(Writer(source, MediaDecoder.MOVIE))

    fun frameFor(source: ViewerGifSource?): F? = shown.value?.takeIf { source != null && it.source == source }?.frame

    @Synchronized
    fun fallbackShown(dataSource: DataSource) {
        fallback = true
        release { true }
        start?.apply {
            decoder = MediaDecoder.COIL
            loadedThrough(if (dataSource == DataSource.NETWORK) MediaStartPath.NETWORK else MediaStartPath.CACHE)
            firstFrame()
            firstMotionUnmeasured()
        }
    }

    internal fun hasShown(source: ViewerGifSource): Boolean = frameFor(source) != null

    @Synchronized
    internal fun streaming() {
        start?.streamRejection = null
    }

    @Synchronized
    internal fun rejected(source: ViewerGifSource) {
        start?.streamRejection = if (hasShown(source)) MediaStreamRejection.AFTER_FIRST_FRAME else MediaStreamRejection.BEFORE_FIRST_FRAME
    }

    @Synchronized
    internal fun stop(player: StreamedViewerGif) {
        val hold = shown.value?.takeIf { it.source == player.source }?.index ?: 0
        held[player.source] = hold
        player.stop(hold)
    }

    @Synchronized
    internal fun retire(source: ViewerGifSource) {
        retiredSources += source
        release { it == source }
    }

    @Synchronized
    internal fun retireAttempt(attempt: Long) {
        retiredAttempts += attempt
        release { it.attempt == attempt }
    }

    @Synchronized
    internal fun retireStreamed(source: ViewerGifSource) {
        retiredWriters += Writer(source, MediaDecoder.STREAMING)
    }

    private fun writer(writer: Writer) = ViewerGifWriter<F> { frame, index, partial -> write(writer, frame, index, partial) }

    @Synchronized
    private fun write(writer: Writer, frame: F, index: Int, partial: Boolean) {
        if (!live(writer) || writer.decoder == MediaDecoder.STREAMING && held[writer.source]?.let { it != index } == true) return
        val previous = lastIndex.put(writer, index)
        shown.value = ViewerGifShown(writer.source, frame, index.takeIf { writer.decoder == MediaDecoder.STREAMING })
        when {
            !framed -> {
                framed = true
                start?.firstFrame(fromPrefix = partial)
            }
            previous != null && previous != index -> start?.firstMotion()
        }
    }

    private fun live(writer: Writer): Boolean = !fallback && writer.source !in retiredSources &&
        writer.source.attempt !in retiredAttempts && writer !in retiredWriters

    private fun release(matches: (ViewerGifSource) -> Boolean) {
        shown.value?.takeIf { it.frame != null && matches(it.source) }?.let { shown.value = ViewerGifShown(it.source, null, it.index) }
    }
}
