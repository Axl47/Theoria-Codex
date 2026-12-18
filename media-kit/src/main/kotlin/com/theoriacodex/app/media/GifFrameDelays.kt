package com.theoriacodex.app.media

import com.theoriacodex.app.media.gif.GifBlockWalker
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.GifToken
import com.theoriacodex.app.media.gif.asGifInput
import com.theoriacodex.app.media.gif.gifFrameDelayCs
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
                GifToken.GRAPHIC_CONTROL -> if (walker.isCanonicalGraphicControl(length) && gifFrameDelayCs(walker.delayCentiseconds) != walker.delayCentiseconds) {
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

internal fun retimeGifForMovie(bytes: ByteArray): ByteArray {
    val walker = GifBlockWalker(bytes.asGifInput())
    val retimed = mutableListOf<Pair<Int, Int>>()
    val untimed = mutableListOf<Int>()
    val controls = mutableListOf<Int>()
    var centiseconds = 0
    var frames = 0
    try {
        while (true) {
            when (walker.next(bytes.size.toLong())) {
                GifToken.GRAPHIC_CONTROL -> {
                    controls += walker.delayPosition.toInt()
                    centiseconds = walker.delayCentiseconds
                }
                GifToken.IMAGE -> {
                    frames += 1
                    if (controls.isEmpty()) untimed += walker.imagePosition.toInt()
                    controls.forEach { retimed += it to gifFrameDelayCs(centiseconds) }
                    controls.clear()
                }
                GifToken.NEED_DATA, GifToken.TRAILER -> break
                else -> Unit
            }
        }
    } catch (_: GifDecodeException) {
    }
    if (frames < 2) return bytes
    retimed.forEach { (position, delay) -> bytes.writeDelay(position, delay) }
    return if (untimed.isEmpty()) bytes else bytes.withGraphicControlsAt(untimed)
}

private fun ByteArray.writeDelay(position: Int, centiseconds: Int) {
    this[position] = centiseconds.toByte()
    this[position + 1] = (centiseconds shr Byte.SIZE_BITS).toByte()
}

private fun ByteArray.withGraphicControlsAt(positions: List<Int>): ByteArray {
    val control = byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 0, 0, 0, 0)
    control.writeDelay(CONTROL_DELAY_OFFSET, gifFrameDelayCs(0))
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
            access.write(gifFrameDelayCs(0))
        }
        GifDelayPatch.PATCHED
    }

internal enum class GifDelayPatch { NOT_GIF, CLEAN, NEEDS_PATCH, PATCHED }

private const val CONTROL_DELAY_OFFSET = 4
