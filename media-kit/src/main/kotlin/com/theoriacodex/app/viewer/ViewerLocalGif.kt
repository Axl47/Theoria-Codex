package com.theoriacodex.app.viewer

import android.content.Context
import android.net.Uri
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.asGifInput
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import kotlinx.coroutines.flow.MutableStateFlow

internal fun localViewerGifStream(context: Context, location: String): ViewerGifStream? =
    if (location.startsWith("content://", ignoreCase = true)) contentGifStream(context, location) else fileGifStream(File(location))

private fun fileGifStream(file: File): ViewerGifStream? {
    if (!file.isFile) throw FileNotFoundException("local GIF unavailable")
    val length = file.length()
    if (length > MAX_VIEWER_GIF_BYTES) return null
    return completeGifStream(length, file.completeViewerGif()) { position, buffer, offset, count ->
        RandomAccessFile(file, "r").use { it.seek(position); it.read(buffer, offset, count) }
    }
}

private fun contentGifStream(context: Context, location: String): ViewerGifStream? {
    val bytes = try {
        context.contentResolver.openAssetFileDescriptor(Uri.parse(location), "r")?.use { file ->
            file.createInputStream().use { readViewerGifWithinLimits(it, file.length) }
        }
    } catch (_: GifDecodeException) {
        return null
    } ?: throw FileNotFoundException("GIF content unavailable")
    val input = bytes.asGifInput()
    return completeGifStream(bytes.size.toLong(), { bytes }) { position, buffer, offset, count ->
        if (position >= bytes.size) -1 else input.read(position, buffer, offset, count)
    }
}

private fun completeGifStream(length: Long, complete: CompleteViewerGif, read: (Long, ByteArray, Int, Int) -> Int): ViewerGifStream {
    val view = SpoolView(LOCAL_GIF_TRANSFER, length, length, SpoolOutcome.Complete)
    return ViewerGifStream(
        MediaStartPath.CACHE, { view }, MutableStateFlow(view),
        { _, position, buffer, offset, count -> read(position, buffer, offset, count) }, { complete },
    )
}

private const val LOCAL_GIF_TRANSFER = 0L
