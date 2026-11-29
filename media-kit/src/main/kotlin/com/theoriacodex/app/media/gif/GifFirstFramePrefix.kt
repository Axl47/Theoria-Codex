package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason

fun extractFirstGifFramePrefix(input: GifInput, available: Long, maxBytes: Int = MAX_FIRST_FRAME_PREFIX_BYTES): ByteArray? {
    val walker = GifBlockWalker(input)
    while (true) {
        when (walker.next(available)) {
            GifToken.NEED_DATA -> return null
            GifToken.TRAILER -> throw GifDecodeException(Reason.NO_FRAMES, "GIF ends before its first frame")
            GifToken.IMAGE_END -> return copyPrefix(input, walker.position, maxBytes)
            else -> if (walker.position >= maxBytes) {
                throw GifDecodeException(Reason.LIMIT_EXCEEDED, "First frame runs past $maxBytes bytes")
            }
        }
    }
}

private fun copyPrefix(input: GifInput, end: Long, maxBytes: Int): ByteArray {
    if (end >= maxBytes) throw GifDecodeException(Reason.LIMIT_EXCEEDED, "First frame runs past $maxBytes bytes")
    val prefix = ByteArray(end.toInt() + 1)
    input.readFully(0, prefix, 0, end.toInt())
    prefix[end.toInt()] = GIF_TRAILER
    return prefix
}

const val MAX_FIRST_FRAME_PREFIX_BYTES = 64 * 1024 * 1024
private const val GIF_TRAILER: Byte = 0x3B
