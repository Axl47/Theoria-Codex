package com.theoriacodex.app.media

import com.theoriacodex.app.media.gif.GifBlockWalker
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.GifToken
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

internal fun findTinyGifFrameDelays(input: GifInput, length: Long): List<Long>? {
    val walker = GifBlockWalker(input)
    val offsets = mutableListOf<Long>()
    var headerRead = false
    try {
        while (true) {
            when (walker.next(length)) {
                GifToken.HEADER -> headerRead = true
                GifToken.GRAPHIC_CONTROL -> if (walker.isCanonicalGraphicControl(length) && walker.delayCentiseconds < GIF_MIN_DELAY_CS) {
                    offsets += walker.delayPosition
                }
                GifToken.NEED_DATA, GifToken.TRAILER -> return offsets.takeIf { headerRead }
                else -> Unit
            }
        }
    } catch (failure: GifDecodeException) {
        return offsets.takeIf { failure.reason != GifDecodeException.Reason.NOT_A_GIF }
    }
}

internal fun patchTinyGifFrameDelays(file: File, writable: Boolean): GifDelayPatch =
    RandomAccessFile(file, if (writable) "rw" else "r").use { access ->
        val channel = access.channel
        val input = GifInput { position, buffer, offset, length -> channel.read(ByteBuffer.wrap(buffer, offset, length), position) }
        val offsets = findTinyGifFrameDelays(input, channel.size()) ?: return GifDelayPatch.NOT_GIF
        if (offsets.isEmpty()) return GifDelayPatch.CLEAN
        if (!writable) return GifDelayPatch.NEEDS_PATCH
        offsets.forEach { offset ->
            access.seek(offset)
            access.write(GIF_REPLACEMENT_DELAY_CS)
        }
        GifDelayPatch.PATCHED
    }

internal enum class GifDelayPatch { NOT_GIF, CLEAN, NEEDS_PATCH, PATCHED }

private const val GIF_MIN_DELAY_CS = 2
private const val GIF_REPLACEMENT_DELAY_CS = 10
