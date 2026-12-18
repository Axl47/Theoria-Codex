package com.theoriacodex.app.media

import com.theoriacodex.app.media.gif.GifBlockWalker
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.GifToken
import com.theoriacodex.app.media.gif.gifFrameDelayMs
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

internal fun gifBytesForMovie(bytes: ByteArray): ByteArray {
    val length = bytes.size.toLong()
    val walker = GifBlockWalker { position, buffer, offset, count ->
        val read = minOf(count, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + read)
        read
    }
    val untimed = mutableListOf<Int>()
    var timed = false
    try {
        while (true) {
            when (walker.next(length)) {
                GifToken.GRAPHIC_CONTROL -> {
                    timed = true
                    if (walker.isCanonicalGraphicControl(length)) {
                        bytes.writeDelay(walker.delayPosition.toInt(), movieDelayCs(walker.delayCentiseconds))
                    }
                }
                GifToken.IMAGE -> {
                    if (!timed) untimed += walker.imagePosition.toInt()
                    timed = false
                }
                GifToken.NEED_DATA, GifToken.TRAILER -> break
                else -> Unit
            }
        }
    } catch (failure: GifDecodeException) {
        if (failure.reason == GifDecodeException.Reason.NOT_A_GIF) return bytes
    }
    return if (untimed.isEmpty()) bytes else bytes.withGraphicControlsAt(untimed)
}

private fun movieDelayCs(centiseconds: Int): Int = gifFrameDelayMs(centiseconds) / MS_PER_CENTISECOND

private fun ByteArray.writeDelay(position: Int, centiseconds: Int) {
    this[position] = centiseconds.toByte()
    this[position + 1] = (centiseconds shr Byte.SIZE_BITS).toByte()
}

private fun ByteArray.withGraphicControlsAt(positions: List<Int>): ByteArray {
    val control = byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 0, 0, 0, 0)
    control.writeDelay(CONTROL_DELAY_OFFSET, movieDelayCs(0))
    val result = ByteArray(size + positions.size * control.size)
    var copied = 0
    var written = 0
    positions.forEach { position ->
        copyInto(result, written, copied, position)
        written += position - copied
        control.copyInto(result, written)
        written += control.size
        copied = position
    }
    copyInto(result, written, copied)
    return result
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
private const val MS_PER_CENTISECOND = 10
private const val CONTROL_DELAY_OFFSET = 4
