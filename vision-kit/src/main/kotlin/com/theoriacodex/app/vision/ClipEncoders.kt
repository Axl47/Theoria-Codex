package com.theoriacodex.app.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.io.File

interface ClipImageModel : AutoCloseable {
    fun embed(picture: Bitmap): FloatArray
}

interface ClipTextModel : AutoCloseable {
    fun embed(phrase: String): FloatArray
}

class ClipImageEncoder(modelFile: File, threads: Int = WdTaggerRunner.DEFAULT_THREADS) : ClipImageModel {
    private val session = LiteRtSession(modelFile, threads)
    private val preprocessor = ClipPreprocessor()

    override fun embed(picture: Bitmap): FloatArray = session.run { it.writeFloat(preprocessor.input(picture)) }.single()

    override fun close() = session.close()
}

class ClipTextEncoder(modelFile: File, mergesFile: File, threads: Int = WdTaggerRunner.DEFAULT_THREADS) : ClipTextModel {
    private val tokenizer = mergesFile.bufferedReader().use(::ClipTokenizer)
    private val session = LiteRtSession(modelFile, threads)

    override fun embed(phrase: String): FloatArray = session.run { it.writeInt(tokenizer.encode(phrase)) }.single()

    override fun close() = session.close()
}

internal class ClipPreprocessor {
    private val square = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(square)
    private val pixels = IntArray(SIDE * SIDE)
    private val input = FloatArray(3 * SIDE * SIDE)

    fun input(picture: Bitmap): FloatArray {
        val scale = SIDE / minOf(picture.width, picture.height).toFloat()
        val width = picture.width * scale
        val height = picture.height * scale
        val left = (SIDE - width) / 2f
        val top = (SIDE - height) / 2f
        canvas.drawBitmap(picture, null, RectF(left, top, left + width, top + height), FILTER)
        square.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        argbToNormalizedRgbPlanes(pixels, input)
        return input
    }

    companion object {
        const val SIDE = 224
        private val FILTER = Paint(Paint.FILTER_BITMAP_FLAG)
    }
}

internal fun argbToNormalizedRgbPlanes(pixels: IntArray, out: FloatArray) {
    val plane = pixels.size
    require(out.size == 3 * plane) { "expected ${3 * plane} floats, got ${out.size}" }
    for (i in pixels.indices) {
        val p = pixels[i]
        out[i] = ((p shr 16 and 0xFF) / 255f - MEAN_R) / STD_R
        out[plane + i] = ((p shr 8 and 0xFF) / 255f - MEAN_G) / STD_G
        out[2 * plane + i] = ((p and 0xFF) / 255f - MEAN_B) / STD_B
    }
}

private const val MEAN_R = 0.48145466f
private const val MEAN_G = 0.4578275f
private const val MEAN_B = 0.40821073f
private const val STD_R = 0.26862954f
private const val STD_G = 0.26130258f
private const val STD_B = 0.27577711f
