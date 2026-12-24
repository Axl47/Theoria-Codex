package com.theoriacodex.app.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.scale
import coil.ImageLoader
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.size.Dimension
import coil.size.Scale
import coil.request.Options
import com.github.penfeizhou.animation.decode.FrameSeqDecoder
import com.github.penfeizhou.animation.loader.ByteBufferLoader
import com.github.penfeizhou.animation.loader.Loader
import com.github.penfeizhou.animation.webp.WebPDrawable
import com.github.penfeizhou.animation.webp.decode.AnimationFrame
import com.github.penfeizhou.animation.webp.decode.WebPDecoder
import com.github.penfeizhou.animation.webp.io.WebPWriter
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okio.Buffer
import okio.BufferedSource
import okio.sink
import kotlin.math.roundToInt

class AnimatedWebPDecoder(
    private val source: ImageSource,
    private val options: Options,
    private val mode: AnimatedWebPDecodeMode,
    private val declaredHeader: AnimatedWebPHeader,
) : Decoder {
    override suspend fun decode(): DecodeResult = runInterruptible(Dispatchers.IO) {
        val mapped = source.fileOrNull()?.let { mapAnimatedWebPFile(it.toFile()) }
            ?: mapSpooledAnimatedWebP(source.source(), options.context.cacheDir)
        val header = parseAnimatedWebPHeader(mapped.headerBytes())
            ?: throw IOException("Animated WebP header changed before decode")
        if (header != declaredHeader) {
            throw IOException("Animated WebP dimensions changed before decode")
        }
        validateAnimatedWebPCanvas(header)

        val webPDrawable = ParsedWebPDrawable(animatedWebPByteBufferLoader(mapped))
        val intrinsicWidth = webPDrawable.intrinsicWidth
        val intrinsicHeight = webPDrawable.intrinsicHeight
        if (webPDrawable.frameSeqDecoder.frameCount == 0) {
            webPDrawable.stop()
            throw UndecodableImageException("Animated WebP did not parse into any frame")
        }
        if (intrinsicWidth != header.width || intrinsicHeight != header.height) {
            webPDrawable.stop()
            throw IOException(
                "Animated WebP decoded ${intrinsicWidth}x$intrinsicHeight instead of " +
                    "${header.width}x${header.height}",
            )
        }

        when (mode) {
            AnimatedWebPDecodeMode.ANIMATED,
            AnimatedWebPDecodeMode.CONTROLLABLE,
            -> {
                try {
                    webPDrawable.firstFrame(probeSampleSize(header)).recycle()
                } catch (error: Throwable) {
                    webPDrawable.stop()
                    throw error
                }
                DecodeResult(drawable = webPDrawable, isSampled = false)
            }
            AnimatedWebPDecodeMode.STATIC_FIRST_FRAME -> decodeFirstFrame(webPDrawable)
        }
    }

    private fun decodeFirstFrame(drawable: WebPDrawable): DecodeResult {
        val frame = try {
            drawable.firstFrame(sampleSize = 1)
        } finally {
            drawable.stop()
        }
        try {
            val scaledFrame = frame.scaledToward(options)
            val isSampled = scaledFrame !== frame
            if (isSampled) frame.recycle()
            return DecodeResult(scaledFrame.toDrawable(options.context.resources), isSampled)
        } catch (error: Throwable) {
            if (!frame.isRecycled) frame.recycle()
            throw error
        }
    }

    class Factory : Decoder.Factory {
        override fun create(
            result: SourceResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            val requestedMode = options.parameters.value<AnimatedWebPDecodeMode>(
                ANIMATED_WEBP_DECODE_MODE_PARAMETER,
            )
            val mode = requestedMode ?: AnimatedWebPDecodeMode.ANIMATED
            if (mode == AnimatedWebPDecodeMode.ANIMATED) {
                return null
            }
            val header = result.source.source().animatedWebPHeaderOrNull() ?: return null
            return AnimatedWebPDecoder(
                source = result.source,
                options = options,
                mode = mode,
                declaredHeader = header,
            )
        }
    }
}

private class ParsedWebPDrawable(loader: Loader) : WebPDrawable(loader) {
    override fun createFrameSeqDecoder(loader: Loader, listener: FrameSeqDecoder.RenderListener): WebPDecoder =
        ParsedWebPDecoder(loader, listener)
}

private class ParsedWebPDecoder(loader: Loader, listener: FrameSeqDecoder.RenderListener) : WebPDecoder(loader, listener) {
    override fun getBounds(): Rect {
        var bounds = super.getBounds()
        while (fullRect == null) {
            if (Thread.interrupted()) throw InterruptedException()
            bounds = super.getBounds()
        }
        return bounds
    }
}

enum class AnimatedWebPDecodeMode {
    ANIMATED,
    STATIC_FIRST_FRAME,
    CONTROLLABLE,
    ;

    val memoryCacheKey: String
        get() = when (this) {
            ANIMATED -> "animated-webp-v1"
            STATIC_FIRST_FRAME -> STATIC_ANIMATED_WEBP_MEMORY_CACHE_KEY
            CONTROLLABLE -> "controllable-animated-webp-v1"
        }
}

data class AnimatedWebPHeader(
    val width: Int,
    val height: Int,
) {
    val decodedArgbBytes: Long
        get() = width.toLong() * height.toLong() * ARGB_BYTES_PER_PIXEL
}

private fun WebPDrawable.firstFrame(sampleSize: Int): Bitmap {
    val frame = frameSeqDecoder.getFrame(0) as? AnimationFrame
        ?: throw UndecodableImageException("Animated WebP holds no animation frame")
    val bounds = frameSeqDecoder.bounds
    val canvas = createBitmap(maxOf(1, bounds.width() / sampleSize), maxOf(1, bounds.height() / sampleSize))
    val decoded = frame.draw(Canvas(canvas), Paint(Paint.ANTI_ALIAS_FLAG), sampleSize, null, WebPWriter())
    if (decoded == null) {
        canvas.recycle()
        throw UndecodableImageException("Animated WebP first frame did not decode")
    }
    decoded.recycle()
    return canvas
}

private fun probeSampleSize(header: AnimatedWebPHeader): Int =
    Integer.highestOneBit(maxOf(1, minOf(header.width, header.height) / PROBE_SHORT_SIDE_PX))

internal fun animatedWebPByteBufferLoader(buffer: ByteBuffer): ByteBufferLoader {
    return object : ByteBufferLoader() {
        override fun getByteBuffer(): ByteBuffer {
            return buffer.asReadOnlyBuffer()
        }
    }
}

internal fun mapAnimatedWebPFile(file: File, maxBytes: Long = MAX_ANIMATED_WEBP_BYTES): ByteBuffer =
    FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel ->
        val size = channel.size()
        if (size > maxBytes) throw IOException("Animated WebP exceeded the ${maxBytes}-byte decode limit")
        channel.map(FileChannel.MapMode.READ_ONLY, 0L, size)
    }

internal fun mapSpooledAnimatedWebP(
    source: BufferedSource,
    directory: File,
    maxBytes: Long = MAX_ANIMATED_WEBP_BYTES,
): ByteBuffer {
    val spool = File.createTempFile("animated-webp", ".tmp", directory)
    try {
        spool.sink().use { sink ->
            val chunk = Buffer()
            var total = 0L
            while (true) {
                val read = source.read(chunk, ANIMATED_WEBP_SPOOL_CHUNK_BYTES)
                if (read == -1L) break
                total += read
                if (total > maxBytes) throw IOException("Animated WebP exceeded the ${maxBytes}-byte decode limit")
                sink.write(chunk, read)
            }
        }
        return mapAnimatedWebPFile(spool, maxBytes)
    } finally {
        spool.delete()
    }
}

private fun ByteBuffer.headerBytes(): ByteArray =
    ByteArray(minOf(remaining(), WEBP_EXTENDED_HEADER_SIZE)).also { duplicate().get(it) }

fun isAnimatedWebPHeader(bytes: ByteArray): Boolean {
    return parseAnimatedWebPHeader(bytes) != null
}

internal fun parseAnimatedWebPHeader(bytes: ByteArray): AnimatedWebPHeader? {
    if (bytes.size < WEBP_EXTENDED_HEADER_SIZE) return null
    val isAnimated = bytes.matchesAscii(offset = 0, value = "RIFF") &&
        bytes.matchesAscii(offset = 8, value = "WEBP") &&
        bytes.matchesAscii(offset = 12, value = "VP8X") &&
        (bytes[WEBP_FEATURE_FLAGS_OFFSET].toInt() and WEBP_ANIMATION_FLAG) != 0
    if (!isAnimated) return null
    return AnimatedWebPHeader(
        width = bytes.readUnsignedInt24LittleEndian(WEBP_CANVAS_WIDTH_OFFSET) + 1,
        height = bytes.readUnsignedInt24LittleEndian(WEBP_CANVAS_HEIGHT_OFFSET) + 1,
    )
}

internal fun validateAnimatedWebPCanvas(header: AnimatedWebPHeader) {
    if (header.decodedArgbBytes > MAX_ANIMATED_WEBP_DECODED_ARGB_BYTES) {
        throw IOException(
            "Animated WebP ${header.width}x${header.height} needs " +
                "${header.decodedArgbBytes} decoded ARGB bytes; limit is " +
                "$MAX_ANIMATED_WEBP_DECODED_ARGB_BYTES",
        )
    }
}

private fun BufferedSource.animatedWebPHeaderOrNull(): AnimatedWebPHeader? {
    if (!request(WEBP_EXTENDED_HEADER_SIZE.toLong())) return null
    return parseAnimatedWebPHeader(peek().readByteArray(WEBP_EXTENDED_HEADER_SIZE.toLong()))
}

private fun ByteArray.matchesAscii(offset: Int, value: String): Boolean {
    if (offset < 0 || offset + value.length > size) return false
    return value.indices.all { index ->
        this[offset + index].toInt() == value[index].code
    }
}

private fun ByteArray.readUnsignedInt24LittleEndian(offset: Int): Int {
    return (this[offset].toInt() and 0xFF) or
        ((this[offset + 1].toInt() and 0xFF) shl 8) or
        ((this[offset + 2].toInt() and 0xFF) shl 16)
}

private fun Bitmap.scaledToward(options: Options): Bitmap {
    val targetWidth = (options.size.width as? Dimension.Pixels)?.px ?: return this
    val targetHeight = (options.size.height as? Dimension.Pixels)?.px ?: return this
    if (targetWidth <= 0 || targetHeight <= 0) return this
    val widthScale = targetWidth.toFloat() / width.toFloat()
    val heightScale = targetHeight.toFloat() / height.toFloat()
    val scale = when (options.scale) {
        Scale.FILL -> maxOf(widthScale, heightScale)
        Scale.FIT -> minOf(widthScale, heightScale)
    }.coerceAtMost(1f)
    if (scale >= 1f) return this
    val scaledWidth = (width * scale).roundToInt().coerceAtLeast(1)
    val scaledHeight = (height * scale).roundToInt().coerceAtLeast(1)
    return scale(scaledWidth, scaledHeight, filter = true)
}

internal const val MAX_ANIMATED_WEBP_BYTES = 64L * 1024L * 1024L
internal const val MAX_ANIMATED_WEBP_DECODED_ARGB_BYTES = 32L * 1024L * 1024L
const val ANIMATED_WEBP_DECODE_MODE_PARAMETER =
    "com.theoriacodex.app.media.animatedWebPDecodeMode"
const val STATIC_ANIMATED_WEBP_MEMORY_CACHE_KEY = "static-first-frame-v1"
private const val ANIMATED_WEBP_SPOOL_CHUNK_BYTES = 64L * 1024L
private const val WEBP_EXTENDED_HEADER_SIZE = 30
private const val WEBP_FEATURE_FLAGS_OFFSET = 20
private const val WEBP_CANVAS_WIDTH_OFFSET = 24
private const val WEBP_CANVAS_HEIGHT_OFFSET = 27
private const val WEBP_ANIMATION_FLAG = 0x02
private const val ARGB_BYTES_PER_PIXEL = 4L
private const val PROBE_SHORT_SIDE_PX = 64
