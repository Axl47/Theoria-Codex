package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import com.theoriacodex.app.media.gif.GifFrameIndex
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.GifLimits
import java.io.EOFException
import java.io.File
import java.io.InputStream

fun readViewerGifWithinLimits(input: InputStream, size: Long?, limits: GifLimits = GifLimits()): ByteArray {
    if (size != null && size > MAX_VIEWER_GIF_BYTES) throw tooLarge(size)
    val bytes = if (size == null) {
        input.readNBytes(MAX_VIEWER_GIF_BYTES.toInt() + 1).also { if (it.size > MAX_VIEWER_GIF_BYTES) throw tooLarge(it.size.toLong()) }
    } else {
        ByteArray(size.toInt()).also { if (input.readNBytes(it, 0, it.size) < it.size) throw EOFException("GIF ended before its $size bytes") }
    }
    val walk = GifInput { position, buffer, offset, length ->
        val count = minOf(length, bytes.size - position.toInt())
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        count
    }
    try {
        GifFrameIndex(walk, limits).advance(bytes.size.toLong(), inputComplete = true)
    } catch (failure: GifDecodeException) {
        if (failure.reason != Reason.TRUNCATED) throw failure
    }
    return bytes
}

internal fun readViewerGifWithinLimitsOrNull(file: File): ByteArray? =
    try {
        file.inputStream().use { readViewerGifWithinLimits(it, file.length()) }
    } catch (_: GifDecodeException) {
        null
    }

private fun tooLarge(size: Long) = GifDecodeException(Reason.LIMIT_EXCEEDED, "GIF of $size bytes exceeds $MAX_VIEWER_GIF_BYTES bytes")
