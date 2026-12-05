package com.theoriacodex.app.vision

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FrameMixTest {
    @Test
    fun `near copies fold into the first and flat pictures drop (ADR 0092)`() {
        val top = Pattern.TOP.bitmap()
        val left = Pattern.LEFT.bitmap()

        val distinct = distinctPictures(listOf(top, left, Pattern.LEFT.bitmap(), flat(), Pattern.QUARTERS.bitmap()))

        assertEquals(listOf(1, 2, 1), distinct.map(WeightedPicture::weight))
        assertEquals(listOf(top, left), distinct.take(2).map(WeightedPicture::bitmap))
        assertEquals(listOf(2, 1), distinctPictures(listOf(top, left, Pattern.TOP.bitmap())).map(WeightedPicture::weight))
    }

    @Test
    fun `when every picture is flat the first stands for them all (ADR 0092)`() {
        val first = flat()

        val distinct = distinctPictures(listOf(first, flat()))

        assertEquals(listOf(first to 2), distinct.map { it.bitmap to it.weight })
    }

    private fun flat(): Bitmap = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).apply { eraseColor(GREY) }
}

private const val SIDE = 32
private const val GREY = 0xFF808080.toInt()

internal enum class Pattern(val dark: (x: Int, y: Int) -> Boolean) {
    TOP({ _, y -> y < SIDE / 2 }),
    LEFT({ x, _ -> x < SIDE / 2 }),
    QUARTERS({ x, y -> (x < SIDE / 2) == (y < SIDE / 2) }),
    ;

    fun bitmap(): Bitmap {
        val pixels = IntArray(SIDE * SIDE) { if (dark(it % SIDE, it / SIDE)) BLACK else WHITE }
        return Bitmap.createBitmap(pixels, SIDE, SIDE, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val BLACK = 0xFF000000.toInt()
        private const val WHITE = 0xFFFFFFFF.toInt()

        fun of(picture: Bitmap): Pattern {
            val corner = picture.getPixel(0, 0)
            return when {
                picture.getPixel(SIDE - 1, 0) == corner -> TOP
                picture.getPixel(0, SIDE - 1) == corner -> LEFT
                else -> QUARTERS
            }
        }
    }
}
