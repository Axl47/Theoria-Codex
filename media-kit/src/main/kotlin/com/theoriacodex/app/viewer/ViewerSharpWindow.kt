package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.theoriacodex.domain.diagnostics.Diagnostics
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor

data class ViewerSharpWindow(val sample: Int, val rows: IntRange)

fun viewerNeedsSharpWindow(baseWidthPx: Int, sourceWidthPx: Int, shownWidthPx: Float): Boolean =
    minOf(shownWidthPx, sourceWidthPx.toFloat()) > baseWidthPx * SHARPEN_WORTH_RATIO

fun viewerSharpWindow(
    held: ViewerSharpWindow?,
    sourceWidthPx: Int,
    sourceHeightPx: Int,
    baseWidthPx: Int,
    pageWidthPx: Float,
    pageHeightPx: Float,
    viewportTop: Float,
    viewportBottom: Float,
): ViewerSharpWindow? {
    val shows = viewportBottom > maxOf(viewportTop, 0f) && viewportTop < pageHeightPx
    if (!shows || pageWidthPx <= 0f || pageHeightPx <= 0f) return null
    val rowsPerPx = sourceHeightPx / pageHeightPx
    val viewportRows = minOf(viewportBottom - viewportTop, pageHeightPx) * rowsPerPx
    var sample = 1
    while (sourceWidthPx / (sample * 2) >= pageWidthPx) sample *= 2
    fun affordableRows() = MAX_WINDOW_BYTES.toFloat() * sample * sample / (sourceWidthPx * BYTES_PER_PIXEL)
    while (viewportRows > affordableRows()) sample *= 2
    if (!viewerNeedsSharpWindow(baseWidthPx, sourceWidthPx / sample, pageWidthPx)) return null
    val top = viewportTop * rowsPerPx
    val bottom = viewportBottom * rowsPerPx
    val overscan = minOf(viewportRows * OVERSCAN_VIEWPORTS, (affordableRows() - viewportRows) / 2f)
    fun rows(margin: Float) =
        floor(top - margin).toInt().coerceAtLeast(0)..<ceil(bottom + margin).toInt().coerceAtMost(sourceHeightPx)
    val needed = rows(overscan / 2f)
    return if (held != null && held.sample == sample && needed.first >= held.rows.first && needed.last <= held.rows.last) {
        held
    } else {
        ViewerSharpWindow(sample, rows(overscan))
    }
}

class ViewerRegionImage private constructor(
    private val decoder: BitmapRegionDecoder,
    private val file: ParcelFileDescriptor,
) : Closeable {
    val width: Int = decoder.width
    val height: Int = decoder.height

    fun decode(window: ViewerSharpWindow): Bitmap? = attempt("decode part of an image") {
        val options = BitmapFactory.Options().apply { inSampleSize = window.sample }
        decoder.decodeRegion(Rect(0, window.rows.first, width, window.rows.last + 1), options)?.apply { prepareToDraw() }
    }

    override fun close() {
        decoder.recycle()
        file.close()
    }

    companion object {
        @OptIn(ExperimentalCoilApi::class)
        fun open(context: Context, data: Any, diskCacheKey: String?): ViewerRegionImage? =
            attempt("open an image for decoding in parts") {
                if (diskCacheKey == null) {
                    open { openLocal(context, data) }
                } else {
                    context.imageLoader.diskCache?.openSnapshot(diskCacheKey)?.use { snapshot ->
                        open { openFile(snapshot.data.toFile()) }
                    }
                }
            }

        private fun open(descriptor: () -> ParcelFileDescriptor?): ViewerRegionImage? {
            val orientation = ParcelFileDescriptor.AutoCloseInputStream(descriptor() ?: return null).use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
            if (orientation != ExifInterface.ORIENTATION_NORMAL && orientation != ExifInterface.ORIENTATION_UNDEFINED) return null
            val file = descriptor() ?: return null
            var opened: ViewerRegionImage? = null
            try {
                opened = ViewerRegionImage(requireNotNull(BitmapRegionDecoder.newInstance(file)), file)
                return opened
            } finally {
                if (opened == null) file.close()
            }
        }

        private fun openFile(file: File): ParcelFileDescriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)

        private fun openLocal(context: Context, data: Any): ParcelFileDescriptor? {
            val uri = when (data) {
                is File -> return openFile(data)
                is Uri -> data
                is String -> if (data.startsWith('/')) return openFile(File(data)) else Uri.parse(data)
                else -> return null
            }
            return when (uri.scheme) {
                "file" -> uri.path?.let { openFile(File(it)) }
                "content" -> context.contentResolver.openFileDescriptor(uri, "r")
                else -> null
            }
        }
    }
}

private inline fun <T> attempt(what: String, block: () -> T): T? = try {
    block()
} catch (error: IOException) {
    Diagnostics.report("viewer-image", "Could not $what", error)
    null
} catch (error: RuntimeException) {
    Diagnostics.report("viewer-image", "Could not $what", error)
    null
} catch (error: OutOfMemoryError) {
    Diagnostics.report("viewer-image", "Could not $what", error)
    null
}

private const val MAX_WINDOW_BYTES = 48L * 1024 * 1024
private const val BYTES_PER_PIXEL = 4
private const val OVERSCAN_VIEWPORTS = 0.5f
private const val SHARPEN_WORTH_RATIO = 1.02f
