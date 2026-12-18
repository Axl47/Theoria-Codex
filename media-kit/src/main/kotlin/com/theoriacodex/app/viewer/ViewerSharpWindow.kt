package com.theoriacodex.app.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import java.io.Closeable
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

    fun decode(window: ViewerSharpWindow): Bitmap? = attemptImageRead("decode part of an image") {
        val options = BitmapFactory.Options().apply { inSampleSize = window.sample }
        decoder.decodeRegion(Rect(0, window.rows.first, width, window.rows.last + 1), options)?.apply { prepareToDraw() }
    }

    override fun close() {
        decoder.recycle()
        file.close()
    }

    companion object {
        fun open(context: Context, data: Any, diskCacheKey: String?): ViewerRegionImage? =
            attemptImageRead("open an image for decoding in parts") {
                readViewerImageFile(context, data, diskCacheKey) { descriptor ->
                    if (!uprightImage(descriptor)) return@readViewerImageFile null
                    val file = descriptor() ?: return@readViewerImageFile null
                    var opened: ViewerRegionImage? = null
                    try {
                        opened = ViewerRegionImage(requireNotNull(BitmapRegionDecoder.newInstance(file)), file)
                        opened
                    } finally {
                        if (opened == null) file.close()
                    }
                }
            }
    }
}

private const val MAX_WINDOW_BYTES = 48L * 1024 * 1024
private const val BYTES_PER_PIXEL = 4
private const val OVERSCAN_VIEWPORTS = 0.5f
private const val SHARPEN_WORTH_RATIO = 1.02f
