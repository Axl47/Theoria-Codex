package com.theoriacodex.app.media.gif

import java.io.ByteArrayOutputStream
import kotlin.random.Random

enum class ClearPolicy { EARLY, DEFERRED, NEVER }

class FixtureFrame(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val indices: ByteArray,
    val localPalette: IntArray? = null,
    val interlaced: Boolean = false,
    val disposal: Int = 0,
    val delayCentiseconds: Int = 5,
    val transparentIndex: Int? = null,
    val graphicControl: Boolean = true,
    val minCodeSize: Int? = null,
)

class FixtureGif(
    val width: Int,
    val height: Int,
    val frames: List<FixtureFrame>,
    val globalPalette: IntArray? = null,
    val loopCount: Int? = null,
    val version: String = "89a",
    val clearPolicy: ClearPolicy = ClearPolicy.EARLY,
    val subBlockBytes: Int = 255,
    val extraBlocks: Boolean = false,
    val trailer: Boolean = true,
) {
    fun encode(): ByteArray = ByteArrayOutputStream().apply {
        write("GIF$version".toByteArray())
        writeShort(width)
        writeShort(height)
        write(paletteFlags(globalPalette))
        write(0)
        write(0)
        globalPalette?.let { writePalette(it) }
        loopCount?.let { writeLoop(it) }
        if (extraBlocks) writeExtraBlocks()
        frames.forEach { writeFrame(it) }
        if (trailer) write(0x3B)
    }.toByteArray()

    private fun ByteArrayOutputStream.writeFrame(frame: FixtureFrame) {
        if (frame.graphicControl) {
            write(byteArrayOf(0x21, 0xF9.toByte(), 4))
            write((frame.disposal shl 2) or (if (frame.transparentIndex != null) 1 else 0))
            writeShort(frame.delayCentiseconds)
            write(frame.transparentIndex ?: 0)
            write(0)
        }
        write(0x2C)
        writeShort(frame.left)
        writeShort(frame.top)
        writeShort(frame.width)
        writeShort(frame.height)
        write(paletteFlags(frame.localPalette) or (if (frame.interlaced) 0x40 else 0))
        frame.localPalette?.let { writePalette(it) }
        val palette = frame.localPalette ?: globalPalette ?: error("Frame needs a palette")
        val minCodeSize = frame.minCodeSize ?: paletteBits(palette.size).coerceAtLeast(2)
        write(minCodeSize)
        val ordered = if (frame.interlaced) interlace(frame.indices, frame.width, frame.height) else frame.indices
        writeSubBlocks(lzwEncode(ordered, minCodeSize, clearPolicy))
    }

    private fun ByteArrayOutputStream.writeLoop(count: Int) {
        write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        write("NETSCAPE2.0".toByteArray())
        write(byteArrayOf(3, 1))
        writeShort(count)
        write(0)
    }

    private fun ByteArrayOutputStream.writeExtraBlocks() {
        write(byteArrayOf(0x21, 0xFE.toByte()))
        writeSubBlocks("fixture comment".toByteArray())
        write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        write("XMP DataXMP".toByteArray())
        writeSubBlocks(ByteArray(300) { it.toByte() })
        write(byteArrayOf(0x21, 0x01, 12))
        write(ByteArray(12))
        writeSubBlocks("text".toByteArray())
    }

    private fun ByteArrayOutputStream.writeSubBlocks(data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val length = minOf(subBlockBytes, data.size - offset)
            write(length)
            write(data, offset, length)
            offset += length
        }
        write(0)
    }

    private fun ByteArrayOutputStream.writePalette(palette: IntArray) {
        val entries = 1 shl paletteBits(palette.size)
        for (index in 0 until entries) {
            val color = palette.getOrElse(index) { 0 }
            write(color shr 16 and 0xFF)
            write(color shr 8 and 0xFF)
            write(color and 0xFF)
        }
    }

    private fun ByteArrayOutputStream.writeShort(value: Int) {
        write(value and 0xFF)
        write(value shr 8 and 0xFF)
    }

    private fun paletteFlags(palette: IntArray?): Int = if (palette == null) 0 else 0x80 or (paletteBits(palette.size) - 1)
}

fun paletteBits(entries: Int): Int {
    var bits = 1
    while (1 shl bits < entries) bits += 1
    return bits
}

fun interlace(indices: ByteArray, width: Int, height: Int): ByteArray {
    val out = ByteArray(indices.size)
    var written = 0
    for ((start, step) in listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) {
        var y = start
        while (y < height) {
            indices.copyInto(out, written, y * width, y * width + width)
            written += width
            y += step
        }
    }
    return out
}

fun lzwEncode(indices: ByteArray, minCodeSize: Int, policy: ClearPolicy): ByteArray {
    val writer = BitWriter()
    val clear = 1 shl minCodeSize
    val end = clear + 1
    val table = EncoderTable.codes
    val stamps = EncoderTable.stamps
    var codeSize = minCodeSize + 1
    var next = end + 1
    var deferredCodes = 0
    fun reset() {
        writer.write(clear, codeSize)
        EncoderTable.generation += 1
        codeSize = minCodeSize + 1
        next = end + 1
        deferredCodes = 0
    }
    reset()
    if (indices.isEmpty()) {
        writer.write(end, codeSize)
        return writer.bytes()
    }
    var current = indices[0].toInt() and 0xFF
    for (position in 1 until indices.size) {
        val pixel = indices[position].toInt() and 0xFF
        val key = (current shl 8) or pixel
        if (stamps[key] == EncoderTable.generation) {
            current = table[key]
            continue
        }
        writer.write(current, codeSize)
        current = pixel
        if (next < 4096) {
            table[key] = next
            stamps[key] = EncoderTable.generation
            next += 1
            if (next - 1 == 1 shl codeSize && codeSize < 12) codeSize += 1
        } else {
            when (policy) {
                ClearPolicy.EARLY -> reset()
                ClearPolicy.DEFERRED -> if (++deferredCodes == DEFERRED_CLEAR_AFTER) reset()
                ClearPolicy.NEVER -> Unit
            }
        }
    }
    writer.write(current, codeSize)
    writer.write(end, codeSize)
    return writer.bytes()
}

private const val DEFERRED_CLEAR_AFTER = 700
val IMAGE_IO_INTERLACE_QUIRK_HEIGHTS = 2..4
private const val MAX_CODES = 4096

private object EncoderTable {
    val codes = IntArray(MAX_CODES shl 8)
    val stamps = IntArray(MAX_CODES shl 8)
    var generation = 0
}

private class BitWriter {
    private val out = ByteArrayOutputStream()
    private var accumulator = 0L
    private var bits = 0

    fun write(code: Int, size: Int) {
        accumulator = accumulator or (code.toLong() shl bits)
        bits += size
        while (bits >= 8) {
            out.write((accumulator and 0xFF).toInt())
            accumulator = accumulator ushr 8
            bits -= 8
        }
    }

    fun bytes(): ByteArray {
        if (bits > 0) out.write((accumulator and 0xFF).toInt())
        return out.toByteArray()
    }
}

fun randomPalette(random: Random, entries: Int): IntArray = IntArray(entries) { random.nextInt(0x1000000) }

fun patternIndices(random: Random, width: Int, height: Int, colors: Int): ByteArray {
    val out = ByteArray(width * height)
    var position = 0
    while (position < out.size) {
        val run = if (random.nextInt(4) == 0) 1 + random.nextInt(24) else 1
        val color = random.nextInt(colors)
        repeat(minOf(run, out.size - position)) { out[position++] = color.toByte() }
    }
    return out
}

fun randomFrame(random: Random, canvasWidth: Int, canvasHeight: Int, colors: Int, configure: FrameOptions = FrameOptions()): FixtureFrame {
    val width = 1 + random.nextInt(canvasWidth)
    val height = 1 + random.nextInt(canvasHeight)
    val left = random.nextInt(canvasWidth - width + 1)
    val top = random.nextInt(canvasHeight - height + 1)
    return FixtureFrame(
        left = left,
        top = top,
        width = width,
        height = height,
        indices = patternIndices(random, width, height, colors),
        localPalette = if (configure.localPalettes && random.nextBoolean()) randomPalette(random, colors) else null,
        interlaced = configure.interlaced && random.nextBoolean() && height !in IMAGE_IO_INTERLACE_QUIRK_HEIGHTS,
        disposal = configure.disposals.random(random),
        delayCentiseconds = random.nextInt(12),
        transparentIndex = if (configure.transparency && random.nextBoolean()) random.nextInt(colors) else null,
    )
}

class FrameOptions(
    val localPalettes: Boolean = false,
    val interlaced: Boolean = false,
    val transparency: Boolean = false,
    val disposals: List<Int> = listOf(0),
)

fun randomGif(seed: Int, width: Int, height: Int, frames: Int, colors: Int, options: FrameOptions, policy: ClearPolicy = ClearPolicy.EARLY): FixtureGif {
    val random = Random(seed)
    return FixtureGif(
        width = width,
        height = height,
        frames = List(frames) { randomFrame(random, width, height, colors, options) },
        globalPalette = randomPalette(random, colors),
        loopCount = 0,
        clearPolicy = policy,
        subBlockBytes = 1 + random.nextInt(255),
        extraBlocks = true,
    )
}

class ByteArrayGifInput(private val bytes: ByteArray) : GifInput {
    var watermark = Long.MAX_VALUE
    var reads = 0

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        check(position >= 0 && position + length <= watermark) { "Read [$position, ${position + length}) past watermark $watermark" }
        reads += 1
        val count = minOf(length.toLong(), bytes.size - position).toInt()
        if (count <= 0) return -1
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }
}
