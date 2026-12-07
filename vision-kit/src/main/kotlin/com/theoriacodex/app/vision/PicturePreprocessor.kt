package com.theoriacodex.app.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF

internal class PicturePreprocessor {
    private val square = SquarePicture(SIDE, SquarePicture.Fit.CONTAIN, Color.WHITE)
    private val input = FloatArray(INPUT_SIZE)

    fun input(picture: Bitmap): FloatArray {
        argbToBgrPlanes(square.pixels(picture), input)
        return input
    }

    companion object {
        const val SIDE = PICTURE_INPUT_PX
        const val INPUT_SIZE = 3 * SIDE * SIDE
    }
}

internal class SquarePicture(private val side: Int, private val fit: Fit, private val background: Int) {
    enum class Fit { CONTAIN, COVER }

    private val square = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(square)
    private val pixels = IntArray(side * side)

    fun pixels(picture: Bitmap): IntArray {
        val shortest = minOf(picture.width, picture.height).toFloat()
        val longest = maxOf(picture.width, picture.height).toFloat()
        val scale = side / if (fit == Fit.CONTAIN) longest else shortest
        val width = picture.width * scale
        val height = picture.height * scale
        val left = (side - width) / 2f
        val top = (side - height) / 2f
        canvas.drawColor(background, PorterDuff.Mode.SRC)
        canvas.drawBitmap(picture, null, RectF(left, top, left + width, top + height), FILTER)
        square.getPixels(pixels, 0, side, 0, 0, side, side)
        return pixels
    }

    private companion object {
        val FILTER = Paint(Paint.FILTER_BITMAP_FLAG)
    }
}

const val PICTURE_INPUT_PX = 448

internal fun argbToBgrPlanes(pixels: IntArray, out: FloatArray) {
    val plane = pixels.size
    require(out.size == 3 * plane) { "expected ${3 * plane} floats, got ${out.size}" }
    for (i in pixels.indices) {
        val p = pixels[i]
        out[i] = (p and 0xFF) / HALF - 1f
        out[plane + i] = (p shr 8 and 0xFF) / HALF - 1f
        out[2 * plane + i] = (p shr 16 and 0xFF) / HALF - 1f
    }
}

private const val HALF = 127.5f
