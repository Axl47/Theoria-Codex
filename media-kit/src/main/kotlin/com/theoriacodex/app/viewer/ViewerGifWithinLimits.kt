package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import com.theoriacodex.app.media.gif.GifFrameIndex
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.GifLimits
import com.theoriacodex.app.media.gif.readFully
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

fun readViewerGifWithinLimits(channel: FileChannel, limits: GifLimits = GifLimits()): ByteArray {
    val size = channel.size()
    if (size > MAX_VIEWER_GIF_BYTES) {
        throw GifDecodeException(Reason.LIMIT_EXCEEDED, "GIF of $size bytes exceeds $MAX_VIEWER_GIF_BYTES bytes")
    }
    val input = GifInput { position, buffer, offset, length -> channel.read(ByteBuffer.wrap(buffer, offset, length), position) }
    try {
        GifFrameIndex(input, limits).advance(size, inputComplete = true)
    } catch (failure: GifDecodeException) {
        if (failure.reason == Reason.LIMIT_EXCEEDED) throw failure
    }
    return ByteArray(size.toInt()).also { bytes -> input.readFully(0, bytes, 0, bytes.size) }
}

internal fun readViewerGifWithinLimitsOrNull(file: File): ByteArray? =
    try {
        RandomAccessFile(file, "r").channel.use { readViewerGifWithinLimits(it) }
    } catch (_: GifDecodeException) {
        null
    }
