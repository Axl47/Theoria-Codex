package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import java.io.EOFException

fun interface GifInput {
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

internal fun GifInput.readFully(position: Long, buffer: ByteArray, offset: Int, length: Int) {
    var filled = 0
    while (filled < length) {
        val read = read(position + filled, buffer, offset + filled, length - filled)
        if (read <= 0) throw EOFException("GIF input ended at ${position + filled}, before its committed ${position + length} bytes")
        filled += read
    }
}

interface StreamingGifDecoder {
    val width: Int
    val height: Int
    val loopCount: Int?
    val frameCount: Int
    val allFramesKnown: Boolean

    fun frameDelayMs(index: Int): Int

    fun advance(available: Long, inputComplete: Boolean): GifStep

    fun copyPixels(into: IntArray)

    fun seek(frameIndex: Int)
}

sealed interface GifStep {
    data object NeedMoreData : GifStep

    data class Frame(val index: Int, val delayMs: Int) : GifStep

    data object End : GifStep
}

data class GifLimits(
    val maxCanvasPixels: Int = 8 * 1024 * 1024,
    val maxFrames: Int = 50_000,
    val maxSnapshotBytes: Long = 32L * 1024 * 1024,
)

class GifDecodeException(val reason: Reason, message: String) : Exception(message) {
    enum class Reason { NOT_A_GIF, CORRUPT, TRUNCATED, LIMIT_EXCEEDED, NO_FRAMES }
}

internal fun gifFrameDelayMs(centiseconds: Int): Int {
    val delayMs = centiseconds * MS_PER_CENTISECOND
    return if (delayMs <= MIN_HONOURED_DELAY_MS) CLAMPED_DELAY_MS else delayMs
}

internal fun GifBlockWalker.requireEndAt(available: Long, frames: Int) {
    if (frames == 0 || !atBlockBoundary(available)) {
        throw GifDecodeException(Reason.TRUNCATED, "GIF ends at byte $available inside a block")
    }
}

internal fun GifBlockWalker.requireCanvas(limits: GifLimits): Long {
    if (canvasWidth == 0 || canvasHeight == 0) throw GifDecodeException(Reason.CORRUPT, "Empty ${canvasWidth}x$canvasHeight canvas")
    val pixels = canvasWidth.toLong() * canvasHeight
    if (pixels > limits.maxCanvasPixels) {
        throw GifDecodeException(Reason.LIMIT_EXCEEDED, "Canvas ${canvasWidth}x$canvasHeight exceeds ${limits.maxCanvasPixels} pixels")
    }
    return pixels
}

internal fun GifBlockWalker.requireFrame(index: Int, isNew: Boolean, limits: GifLimits) {
    if (isNew && index >= limits.maxFrames) throw GifDecodeException(Reason.LIMIT_EXCEEDED, "More than ${limits.maxFrames} frames")
    if (imageWidth.toLong() * imageHeight > limits.maxCanvasPixels) {
        throw GifDecodeException(Reason.LIMIT_EXCEEDED, "Frame ${imageWidth}x$imageHeight exceeds ${limits.maxCanvasPixels} pixels")
    }
    if (!hasLocalPalette && !hasGlobalPalette) throw GifDecodeException(Reason.CORRUPT, "Frame $index has no colour table")
}

internal fun requireGifFrames(frames: Int) {
    if (frames == 0) throw GifDecodeException(Reason.NO_FRAMES, "GIF has no frames")
}

fun streamingGifDecoder(input: GifInput, limits: GifLimits = GifLimits()): StreamingGifDecoder =
    KotlinGifDecoder(input, limits)

fun StreamingGifDecoder.frameAt(positionMs: Long): Int {
    var elapsed = 0L
    for (index in 0 until frameCount) {
        elapsed += frameDelayMs(index)
        if (positionMs < elapsed) return index
    }
    return (frameCount - 1).coerceAtLeast(0)
}

private const val MS_PER_CENTISECOND = 10
private const val MIN_HONOURED_DELAY_MS = 10
private const val CLAMPED_DELAY_MS = 100
