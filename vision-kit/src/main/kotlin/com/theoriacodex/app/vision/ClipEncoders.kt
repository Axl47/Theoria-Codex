package com.theoriacodex.app.vision

import android.graphics.Bitmap
import android.graphics.Color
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

    override fun embed(picture: Bitmap): FloatArray {
        val input = readInput { preprocessor.input(picture) }
        return session.run { it.writeFloat(input) }.single()
    }

    override fun close() = session.close()
}

class ClipTextEncoder(modelFile: File, mergesFile: File, threads: Int = WdTaggerRunner.DEFAULT_THREADS) : ClipTextModel {
    private val tokenizer = mergesFile.bufferedReader().use(::ClipTokenizer)
    private val session = LiteRtSession(modelFile, threads)

    override fun embed(phrase: String): FloatArray {
        val tokens = readInput { tokenizer.encode(phrase) }
        return session.run { it.writeInt(tokens) }.single()
    }

    override fun close() = session.close()
}

internal class ClipPreprocessor {
    private val square = SquarePicture(SIDE, SquarePicture.Fit.COVER, Color.BLACK)
    private val input = FloatArray(3 * SIDE * SIDE)

    fun input(picture: Bitmap): FloatArray {
        argbToNormalizedRgbPlanes(square.pixels(picture), input)
        return input
    }

    companion object {
        const val SIDE = 224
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
