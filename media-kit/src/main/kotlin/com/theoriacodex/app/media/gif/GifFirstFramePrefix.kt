package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason

fun extractFirstGifFramePrefix(input: GifInput, available: Long, maxBytes: Int = MAX_FIRST_FRAME_PREFIX_BYTES): ByteArray? =
    GifFirstFrameFinder(input, maxBytes).advance(available)

class GifFirstFrameFinder(private val input: GifInput, private val maxBytes: Int = MAX_FIRST_FRAME_PREFIX_BYTES) {
    private val walker = GifBlockWalker(input)

    fun advance(available: Long): ByteArray? {
        val scanned = minOf(available, maxBytes - 1L)
        while (true) {
            when (walker.next(scanned)) {
                GifToken.NEED_DATA -> if (available > scanned) {
                    throw GifDecodeException(Reason.LIMIT_EXCEEDED, "First frame runs past $maxBytes bytes")
                } else {
                    return null
                }
                GifToken.TRAILER -> throw GifDecodeException(Reason.NO_FRAMES, "GIF ends before its first frame")
                GifToken.IMAGE_END -> return copyPrefix(input, walker.position.toInt())
                else -> Unit
            }
        }
    }
}

private fun copyPrefix(input: GifInput, end: Int): ByteArray {
    val prefix = ByteArray(end + 1)
    input.readFully(0, prefix, 0, end)
    prefix[end] = GIF_TRAILER
    return prefix
}

const val MAX_FIRST_FRAME_PREFIX_BYTES = 64 * 1024 * 1024
private const val GIF_TRAILER: Byte = 0x3B
