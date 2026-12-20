package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifFrameIndex
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.GifLimits
import com.theoriacodex.app.media.gif.GifStep
import com.theoriacodex.app.media.gif.GifTimeline
import com.theoriacodex.app.media.gif.StreamingGifDecoder
import com.theoriacodex.app.media.gif.streamingGifDecoder
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolRestartedException
import com.theoriacodex.app.media.spool.SpoolView
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class ViewerGifTimeline internal constructor(
    internal val frames: GifTimeline,
    val moving: Boolean,
    releasedUntilMs: Long = Long.MAX_VALUE,
    transferEnded: Boolean = false,
) {
    val width: Int get() = frames.width
    val height: Int get() = frames.height
    val complete: Boolean get() = frames.complete
    val settled: Boolean = frames.complete && transferEnded
    val lastFrame: Int get() = frames.frameCount - 1
    val durationMs: Long = frames.durationMs.coerceAtLeast(1L)
    val playableUntilMs: Long = if (moving) minOf(durationMs, releasedUntilMs.coerceAtLeast(1L)) else frames.frameEndMs(0)

    fun stalled(positionMs: Long, playing: Boolean): Boolean = moving && !complete && playing && positionMs >= playableUntilMs - 1

    internal fun sameAs(other: ViewerGifTimeline?): Boolean = other != null && other.moving == moving &&
        other.frames.frameCount == frames.frameCount && other.complete == complete && other.settled == settled && other.width == width &&
        other.playableUntilMs == playableUntilMs
}

class StreamedViewerGif internal constructor(
    val source: ViewerGifSource,
    private val currentView: () -> SpoolView,
    private val readSpool: (SpoolView, Long, ByteArray, Int, Int) -> Int,
    val motionStart: MediaMotionStart,
    clock: () -> Long,
    limits: GifLimits = GifLimits(),
) {
    private val input = GifInput { position, buffer, offset, length ->
        val view = currentView()
        if (view.transferId != transferId) throw SpoolRestartedException()
        readSpool(view, position, buffer, offset, length)
    }
    internal val transferId: Long get() = source.transferId

    private class Raster(val index: GifFrameIndex, val decoder: StreamingGifDecoder) {
        var pixels = IntArray(0)
        var shown = NONE
    }

    @Volatile
    private var raster: Raster? = Raster(GifFrameIndex(input, limits), streamingGifDecoder(input, limits))
    private val rate = TransferRate(clock)
    private val published = MutableStateFlow<ViewerGifTimeline?>(null)
    private val failed = MutableStateFlow<Exception?>(null)

    val timeline: StateFlow<ViewerGifTimeline?> = published

    val lane = ViewerGifLane()

    @Volatile
    var motionOpening: GifMotionOpening? = null
        private set

    @Volatile
    private var fileComplete = false

    @Volatile
    internal var indexRefused = false
        private set

    val partial: Boolean get() = published.value?.complete != true && !fileComplete

    private var releasedUntilMs = Long.MAX_VALUE

    internal val failure: StateFlow<Exception?> = failed

    internal fun release() {
        raster = null
    }

    internal fun offer(view: SpoolView, current: Boolean) {
        val index = raster?.index ?: return
        if (view.transferId != transferId) return
        if (view.outcome == SpoolOutcome.Complete) fileComplete = true
        rate.observe(view.contiguousPrefix)
        val complete = view.outcome == SpoolOutcome.Complete
        val frames = try {
            when {
                current -> index.advance(view.contiguousPrefix, complete)
                (published.value?.frames?.frameCount ?: 0) < NEIGHBOUR_FRAMES -> index.advance(view.contiguousPrefix, complete, NEIGHBOUR_FRAMES)
                else -> return
            }
        } catch (_: SpoolRestartedException) {
            return
        } catch (failure: GifDecodeException) {
            indexRefused = true
            throw failure
        }
        if (frames.frameCount == 0) return
        val progress = GifMotionProgress(frames.durationMs, frames.frameCount, frames.indexedBytes, view.totalLength, rate.bytesPerSecond, frames.complete)
        if (motionOpening == null) {
            motionOpening = gifMotionRule(motionStart, progress)?.let { rule -> GifMotionOpening(rule, progress.arrivedBytes, progress.arrivedPlayMs, progress.bytesPerSecond) }
            if (motionOpening != null && motionStart != MediaMotionStart.INSTANT) releasedUntilMs = progress.arrivedPlayMs
        } else if (releasedUntilMs < progress.arrivedPlayMs && gifMotionRule(motionStart, progress, heldAtMs = releasedUntilMs) != null) {
            releasedUntilMs = progress.arrivedPlayMs
        }
        val next = ViewerGifTimeline(frames, moving = motionOpening != null, releasedUntilMs, transferEnded = view.outcome != null)
        if (!next.sameAs(published.value)) published.value = next
    }

    fun frameAt(positionMs: Long): Int = published.value?.frames?.frameAt(positionMs) ?: 0

    fun draw(target: Bitmap, requested: Int): Int? {
        val frames = published.value ?: return null
        val pixels = decode(requested) ?: return null
        target.setPixels(pixels, 0, frames.width, 0, 0, frames.width, frames.height)
        return requested
    }

    internal fun decodeFrame(requested: Int): IntArray? = decode(requested)

    private fun decode(frame: Int): IntArray? {
        val held = raster ?: return null
        if (frame == held.shown) return held.pixels
        if (failed.value != null) return null
        val view = currentView()
        if (view.transferId != transferId) return null
        return try {
            val decoder = held.decoder
            decoder.seek(frame)
            while (true) {
                val step = decoder.advance(view.contiguousPrefix, view.outcome == SpoolOutcome.Complete)
                if (step !is GifStep.Frame) return null
                if (step.index == frame) break
            }
            val size = decoder.width * decoder.height
            if (held.pixels.size != size) held.pixels = IntArray(size)
            decoder.copyPixels(held.pixels)
            held.shown = frame
            held.pixels
        } catch (failure: GifDecodeException) {
            failed.value = failure
            null
        } catch (_: SpoolRestartedException) {
            null
        } catch (failure: IOException) {
            failed.value = failure
            null
        }
    }

    private companion object {
        const val NONE = -1
        const val NEIGHBOUR_FRAMES = 1
    }
}
