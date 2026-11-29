package com.theoriacodex.app.media

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels

internal fun findTinyGifFrameDelays(input: InputStream): List<Long>? {
    val gif = GifBlockInput(input)
    val header = gif.readBytes(GIF_HEADER_BYTES) ?: return null
    if (!header.isGifSignature()) return null
    val screen = gif.readBytes(GIF_SCREEN_DESCRIPTOR_BYTES) ?: return emptyList()
    val offsets = mutableListOf<Long>()
    if (!gif.skipColorTable(screen[GIF_SCREEN_PACKED_FIELD].toInt())) return offsets
    while (true) {
        val complete = when (gif.read()) {
            GIF_EXTENSION -> gif.readExtension(offsets)
            GIF_IMAGE -> gif.skipImage()
            else -> false
        }
        if (!complete) return offsets
    }
}

internal fun patchTinyGifFrameDelays(file: File, writable: Boolean): GifDelayPatch =
    RandomAccessFile(file, if (writable) "rw" else "r").use { access ->
        val offsets = findTinyGifFrameDelays(BufferedInputStream(Channels.newInputStream(access.channel), GIF_READ_BUFFER_BYTES))
            ?: return GifDelayPatch.NOT_GIF
        if (offsets.isEmpty()) return GifDelayPatch.CLEAN
        if (!writable) return GifDelayPatch.NEEDS_PATCH
        offsets.forEach { offset ->
            access.seek(offset)
            access.write(GIF_REPLACEMENT_DELAY_CS)
        }
        GifDelayPatch.PATCHED
    }

internal enum class GifDelayPatch { NOT_GIF, CLEAN, NEEDS_PATCH, PATCHED }

private class GifBlockInput(private val input: InputStream) {
    var position = 0L
        private set

    fun read(): Int = input.read().also { if (it >= 0) position++ }

    fun readBytes(count: Int): ByteArray? {
        val bytes = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val read = input.read(bytes, filled, count - filled)
            if (read < 0) return null
            filled += read
        }
        position += count
        return bytes
    }

    fun skip(count: Int): Boolean {
        var remaining = count.toLong()
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
                position += skipped
            } else if (read() < 0) {
                return false
            } else {
                remaining--
            }
        }
        return true
    }

    fun skipColorTable(packed: Int): Boolean =
        packed and GIF_COLOR_TABLE_FLAG == 0 || skip(GIF_RGB_BYTES shl ((packed and GIF_COLOR_TABLE_SIZE_MASK) + 1))

    fun readExtension(offsets: MutableList<Long>): Boolean {
        val label = read()
        val size = read()
        if (label < 0 || size < 0) return false
        if (label != GIF_GRAPHIC_CONTROL_LABEL || size != GIF_GRAPHIC_CONTROL_BYTES) return skipSubBlocks(size)
        val delayOffset = position + 1
        val fields = readBytes(GIF_GRAPHIC_CONTROL_BYTES) ?: return false
        val terminator = read()
        if (terminator < 0) return false
        val delay = (fields[1].toInt() and BYTE_MASK) or ((fields[2].toInt() and BYTE_MASK) shl Byte.SIZE_BITS)
        if (terminator == 0 && delay < GIF_MIN_DELAY_CS) offsets += delayOffset
        return skipSubBlocks(terminator)
    }

    fun skipImage(): Boolean {
        val descriptor = readBytes(GIF_IMAGE_DESCRIPTOR_BYTES) ?: return false
        if (!skipColorTable(descriptor[GIF_IMAGE_PACKED_FIELD].toInt())) return false
        if (read() < 0) return false
        val size = read()
        return size >= 0 && skipSubBlocks(size)
    }

    private fun skipSubBlocks(firstSize: Int): Boolean {
        var size = firstSize
        while (size > 0) {
            if (!skip(size)) return false
            size = read()
            if (size < 0) return false
        }
        return true
    }
}

private fun ByteArray.isGifSignature(): Boolean =
    this[0] == 'G'.code.toByte() && this[1] == 'I'.code.toByte() && this[2] == 'F'.code.toByte() &&
        this[3] == '8'.code.toByte() && (this[4] == '7'.code.toByte() || this[4] == '9'.code.toByte()) &&
        this[5] == 'a'.code.toByte()

internal const val GIF_MIN_DELAY_CS = 2
internal const val GIF_REPLACEMENT_DELAY_CS = 10
private const val GIF_HEADER_BYTES = 6
private const val GIF_SCREEN_DESCRIPTOR_BYTES = 7
private const val GIF_SCREEN_PACKED_FIELD = 4
private const val GIF_IMAGE_DESCRIPTOR_BYTES = 9
private const val GIF_IMAGE_PACKED_FIELD = 8
private const val GIF_EXTENSION = 0x21
private const val GIF_IMAGE = 0x2C
private const val GIF_GRAPHIC_CONTROL_LABEL = 0xF9
private const val GIF_GRAPHIC_CONTROL_BYTES = 4
private const val GIF_COLOR_TABLE_FLAG = 0x80
private const val GIF_COLOR_TABLE_SIZE_MASK = 0x07
private const val GIF_RGB_BYTES = 3
private const val BYTE_MASK = 0xFF
private const val GIF_READ_BUFFER_BYTES = 64 * 1024
