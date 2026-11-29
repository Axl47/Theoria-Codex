package com.theoriacodex.app.media.gif

import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.imageio.metadata.IIOMetadataNode
import kotlin.random.Random

data class RenderedFrame(val index: Int, val delayMs: Int, val pixels: IntArray) {
    override fun equals(other: Any?): Boolean =
        other is RenderedFrame && index == other.index && delayMs == other.delayMs && pixels.contentEquals(other.pixels)

    override fun hashCode(): Int = 31 * (31 * index + delayMs) + pixels.contentHashCode()
}

object ImageIoReference {
    fun render(bytes: ByteArray): List<RenderedFrame> {
        val reader = ImageIO.getImageReadersByFormatName("gif").next()
        ImageIO.createImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
            reader.input = stream
            val screen = reader.streamMetadata.getAsTree("javax_imageio_gif_stream_1.0") as IIOMetadataNode
            val descriptor = screen.getElementsByTagName("LogicalScreenDescriptor").item(0) as IIOMetadataNode
            val width = descriptor.getAttribute("logicalScreenWidth").toInt()
            val height = descriptor.getAttribute("logicalScreenHeight").toInt()
            val canvas = IntArray(width * height)
            var previous: IntArray? = null
            var pending: Pair<Int, IntArray>? = null
            return List(reader.getNumImages(true)) { index ->
                pending?.let { (disposal, rect) -> dispose(canvas, width, disposal, rect, previous) }
                val tree = reader.getImageMetadata(index).getAsTree("javax_imageio_gif_image_1.0") as IIOMetadataNode
                val image = node(tree, "ImageDescriptor")
                val control = tree.getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode?
                val left = image.getAttribute("imageLeftPosition").toInt()
                val top = image.getAttribute("imageTopPosition").toInt()
                val raster = reader.read(index)
                val rect = intArrayOf(left, top, minOf(width, left + raster.width), minOf(height, top + raster.height))
                val disposal = DISPOSALS.indexOf(control?.getAttribute("disposalMethod") ?: "none")
                if (disposal == 3) previous = canvas.copyOf()
                for (y in rect[1] until rect[3]) {
                    for (x in rect[0] until rect[2]) {
                        val argb = raster.getRGB(x - left, y - top)
                        if (argb ushr 24 != 0) canvas[y * width + x] = argb
                    }
                }
                pending = disposal to rect
                RenderedFrame(index, browserDelayMs(control?.getAttribute("delayTime")?.toInt() ?: 0), canvas.copyOf())
            }
        }
    }

    private fun dispose(canvas: IntArray, width: Int, disposal: Int, rect: IntArray, previous: IntArray?) {
        for (y in rect[1] until rect[3]) {
            for (x in rect[0] until rect[2]) {
                when (disposal) {
                    2 -> canvas[y * width + x] = 0
                    3 -> canvas[y * width + x] = previous?.get(y * width + x) ?: 0
                }
            }
        }
    }

    private fun node(tree: IIOMetadataNode, name: String) = tree.getElementsByTagName(name).item(0) as IIOMetadataNode

    private fun browserDelayMs(centiseconds: Int): Int = if (centiseconds * 10 <= 10) 100 else centiseconds * 10

    private val DISPOSALS = listOf("none", "doNotDispose", "restoreToBackgroundColor", "restoreToPrevious")
}

fun decodeAll(bytes: ByteArray, chunks: (Long) -> Long = { bytes.size.toLong() }, limits: GifLimits = GifLimits()): List<RenderedFrame> {
    val input = ByteArrayGifInput(bytes)
    val decoder = streamingGifDecoder(input, limits)
    val frames = mutableListOf<RenderedFrame>()
    var available = 0L
    var calls = 0
    while (true) {
        val complete = available >= bytes.size
        input.watermark = available
        calls += 1
        check(calls <= bytes.size * 4 + 64) { "Decoder made no progress" }
        when (val step = decoder.advance(available, complete)) {
            GifStep.NeedMoreData -> available = minOf(bytes.size.toLong(), chunks(available).coerceAtLeast(available + 1))
            is GifStep.Frame -> frames += RenderedFrame(step.index, step.delayMs, IntArray(decoder.width * decoder.height).also(decoder::copyPixels))
            GifStep.End -> return frames
        }
    }
}

fun byteByByte(): (Long) -> Long = { it + 1 }

fun randomChunks(seed: Int): (Long) -> Long {
    val random = Random(seed)
    return { it + 1 + random.nextInt(if (random.nextInt(5) == 0) 4000 else 40) }
}
