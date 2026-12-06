package com.theoriacodex.app.vision

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

object PictureEmbedding {
    fun bytesFor(dimensions: Int): Int = dimensions + Float.SIZE_BYTES

    fun encode(values: FloatArray): ByteArray {
        val largest = values.maxOfOrNull(::abs) ?: 0f
        val scale = if (largest == 0f) 1f else largest / MAX
        val out = ByteBuffer.allocate(bytesFor(values.size)).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { out.put((it / scale).roundToInt().coerceIn(-MAX.toInt(), MAX.toInt()).toByte()) }
        out.putFloat(scale)
        return out.array()
    }

    fun decode(bytes: ByteArray): FloatArray {
        require(bytes.size > Float.SIZE_BYTES) { "embedding of ${bytes.size} bytes" }
        val dimensions = bytes.size - Float.SIZE_BYTES
        val scale = ByteBuffer.wrap(bytes, dimensions, Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).float
        return FloatArray(dimensions) { bytes[it] * scale }
    }

    private const val MAX = 127f
}

class PictureVector private constructor(private val values: ByteArray, private val normSquared: Long) {
    fun likeness(other: PictureVector): Float? {
        if (values.size != other.values.size) return null
        var dot = 0L
        for (i in values.indices) dot += values[i] * other.values[i]
        return (dot / sqrt(normSquared.toDouble() * other.normSquared.toDouble())).toFloat().coerceIn(-1f, 1f)
    }

    companion object {
        fun of(bytes: ByteArray?): PictureVector? {
            if (bytes == null || bytes.size <= Float.SIZE_BYTES) return null
            val dimensions = bytes.size - Float.SIZE_BYTES
            val scale = ByteBuffer.wrap(bytes, dimensions, Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).float
            if (!scale.isFinite() || scale <= 0f) return null
            val values = bytes.copyOf(dimensions)
            var normSquared = 0L
            for (value in values) normSquared += value * value
            return if (normSquared == 0L) null else PictureVector(values, normSquared)
        }
    }
}
