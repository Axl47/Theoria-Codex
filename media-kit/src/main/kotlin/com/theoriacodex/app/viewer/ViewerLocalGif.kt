package com.theoriacodex.app.viewer

import android.content.Context
import android.net.Uri
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.asGifInput
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.Channels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

internal suspend fun <T> openLocalViewerGif(context: Context, location: String, block: suspend (ViewerGifStream) -> T): T {
    if (location.startsWith("content://", ignoreCase = true)) {
        val bytes = withContext(Dispatchers.IO) { readContentGif(context, location) }
        val input = bytes.asGifInput()
        return block(
            completeGifStream(bytes.size.toLong(), { bytes.copyOf() }) { position, buffer, offset, count ->
                if (position >= bytes.size) -1 else input.read(position, buffer, offset, count)
            },
        )
    }
    return withContext(Dispatchers.IO) { RandomAccessFile(location, "r").use { file -> playFile(file, block) } }
}

private suspend fun <T> playFile(file: RandomAccessFile, block: suspend (ViewerGifStream) -> T): T {
    val channel = file.channel
    val length = channel.size()
    if (length > MAX_VIEWER_GIF_BYTES) throw gifTooLarge(length)
    val complete = CompleteViewerGif {
        try {
            readViewerGifWithinLimits(Channels.newInputStream(channel.position(0L)), length)
        } catch (_: GifDecodeException) {
            null
        }
    }
    return block(
        completeGifStream(length, complete) { position, buffer, offset, count ->
            channel.read(ByteBuffer.wrap(buffer, offset, count), position)
        },
    )
}

private fun readContentGif(context: Context, location: String): ByteArray =
    context.contentResolver.openAssetFileDescriptor(Uri.parse(location), "r")?.use { file ->
        file.createInputStream().use { readViewerGifWithinLimits(it, file.length) }
    } ?: throw FileNotFoundException("GIF content unavailable")

private fun completeGifStream(length: Long, complete: CompleteViewerGif, read: (Long, ByteArray, Int, Int) -> Int): ViewerGifStream {
    val view = SpoolView(ViewerGifSource.LOCAL_TRANSFER, length, length, SpoolOutcome.Complete)
    return ViewerGifStream(
        MediaStartPath.CACHE, { view }, MutableStateFlow(view),
        { _, position, buffer, offset, count -> read(position, buffer, offset, count) }, { complete },
    )
}
