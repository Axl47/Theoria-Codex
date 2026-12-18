package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Size
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

fun readViewerImageSize(context: Context, location: String): Size? = attemptImageRead("read an image's size", ::missingFile) {
    val diskCacheKey = location.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
    readViewerImageFile(context, location, diskCacheKey) { descriptor ->
        if (!uprightImage(descriptor)) return@readViewerImageFile null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        descriptor()?.use { BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, bounds) }
        Size(bounds.outWidth, bounds.outHeight).takeIf { it.width > 0 && it.height > 0 }
    }
}

@OptIn(ExperimentalCoilApi::class)
internal fun <T> readViewerImageFile(
    context: Context,
    data: Any,
    diskCacheKey: String?,
    read: (descriptor: () -> ParcelFileDescriptor?) -> T?,
): T? = if (diskCacheKey == null) {
    read { openLocalImage(context, data) }
} else {
    context.imageLoader.diskCache?.openSnapshot(diskCacheKey)?.use { snapshot -> read { openImageFile(snapshot.data.toFile()) } }
}

internal fun uprightImage(descriptor: () -> ParcelFileDescriptor?): Boolean {
    val orientation = ParcelFileDescriptor.AutoCloseInputStream(descriptor() ?: return false).use {
        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }
    return orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED
}

private fun openImageFile(file: File): ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)

private fun openLocalImage(context: Context, data: Any): ParcelFileDescriptor? {
    val uri = when (data) {
        is File -> return openImageFile(data)
        is Uri -> data
        is String -> if (data.startsWith('/')) return openImageFile(File(data)) else Uri.parse(data)
        else -> return null
    }
    return when (uri.scheme) {
        "file" -> uri.path?.let { openImageFile(File(it)) }
        "content" -> context.contentResolver.openFileDescriptor(uri, "r")
        else -> null
    }
}

internal inline fun <T> attemptImageRead(what: String, expected: (Throwable) -> Boolean = { false }, block: () -> T): T? = try {
    block()
} catch (error: IOException) {
    if (!expected(error)) Diagnostics.report("viewer-image", "Could not $what", error)
    null
} catch (error: RuntimeException) {
    if (!expected(error)) Diagnostics.report("viewer-image", "Could not $what", error)
    null
} catch (error: OutOfMemoryError) {
    Diagnostics.report("viewer-image", "Could not $what", error)
    null
}

private fun missingFile(error: Throwable) = error is FileNotFoundException || error is SecurityException
