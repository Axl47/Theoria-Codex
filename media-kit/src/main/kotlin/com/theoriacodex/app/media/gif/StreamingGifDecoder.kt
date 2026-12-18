package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import java.io.EOFException

fun interface GifInput {
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

internal fun ByteArray.asGifInput() = GifInput { position, buffer, offset, length ->
    val count = minOf(length, size - position.toInt())
    copyInto(buffer, offset, position.toInt(), position.toInt() + count)
    count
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

internal fun gifFrameDelayMs(centiseconds: Int): Int = gifFrameDelayCs(centiseconds) * MS_PER_CENTISECOND

internal fun gifFrameDelayCs(centiseconds: Int): Int =
    if (centiseconds * MS_PER_CENTISECOND <= MIN_HONOURED_DELAY_MS) CLAMPED_DELAY_MS / MS_PER_CENTISECOND else centiseconds

internal fun requireGifFrames(frames: Int) {
    if (frames == 0) throw GifDecodeException(Reason.NO_FRAMES, "GIF has no frames")
}

fun streamingGifDecoder(input: GifInput, limits: GifLimits = GifLimits()): StreamingGifDecoder =
    KotlinGifDecoder(input, limits)

private const val MS_PER_CENTISECOND = 10
private const val MIN_HONOURED_DELAY_MS = 10
private const val CLAMPED_DELAY_MS = 100
