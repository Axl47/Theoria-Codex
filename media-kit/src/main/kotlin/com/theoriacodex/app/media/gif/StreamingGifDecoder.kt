package com.theoriacodex.app.media.gif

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
