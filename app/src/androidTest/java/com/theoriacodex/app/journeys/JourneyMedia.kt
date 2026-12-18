package com.theoriacodex.app.journeys

import android.graphics.Color
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream

internal const val LITERAL_GIF_FRAME_MS = 100L
private const val MS_PER_CENTISECOND = 10L
private const val PALETTE_SIZE = 256
private const val LZW_MIN_CODE_SIZE = 8
private const val CLEAR_CODE = 256
private const val END_CODE = 257
private const val CODE_BITS = 9
private const val LITERAL_RUN = 250
private const val MAX_SUB_BLOCK = 255
private const val VIEWER_SAMPLE_X_FRACTION = 0.3f

internal fun twoFrameWebp(): ByteArray = webpAsset("two-frame")

internal fun sevenFrameWebp(): ByteArray = webpAsset("seven-frame")

private fun webpAsset(name: String): ByteArray = InstrumentationRegistry.getInstrumentation().context.assets
    .open("animated/$name.webp.b64").bufferedReader().use { it.readText() }.trim().let { Base64.decode(it, Base64.DEFAULT) }

internal fun twoFrameGif(): ByteArray {
    val size = 32
    val out = ByteArrayOutputStream()
    fun short(value: Int) {
        out.write(value and 0xFF)
        out.write(value shr 8 and 0xFF)
    }
    out.write("GIF89a".toByteArray())
    short(size)
    short(size)
    out.write(byteArrayOf(0x80.toByte(), 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0, 0xFF.toByte()))
    out.write(byteArrayOf(0x21, 0xFF.toByte(), 11) + "NETSCAPE2.0".toByteArray() + byteArrayOf(3, 1, 0, 0, 0))
    repeat(2) { color ->
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 50, 0, 0, 0))
        out.write(0x2C)
        short(0)
        short(0)
        short(size)
        short(size)
        out.write(0)
        out.write(2)
        val bits = buildList {
            repeat(size * size / 2) { addAll(listOf(4, color, color)) }
            add(5)
        }
        var buffer = 0
        var filled = 0
        val data = ByteArrayOutputStream()
        bits.forEach { code ->
            buffer = buffer or (code shl filled)
            filled += 3
            while (filled >= 8) {
                data.write(buffer and 0xFF)
                buffer = buffer shr 8
                filled -= 8
            }
        }
        if (filled > 0) data.write(buffer and 0xFF)
        data.toByteArray().toList().chunked(255).forEach { block ->
            out.write(block.size)
            out.write(block.toByteArray())
        }
        out.write(0)
    }
    out.write(0x3B)
    return out.toByteArray()
}

internal fun viewerMediaColour(): Int {
    val screen = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
    return screen.getPixel((screen.width * VIEWER_SAMPLE_X_FRACTION).toInt(), screen.height / 2).also { screen.recycle() }
}

internal fun literalGifColour(frame: Int): Int = Color.rgb(frame * 37 and 0xFF, frame * 91 and 0xFF, frame * 151 and 0xFF)

internal fun literalGif(width: Int, height: Int, frames: Int): ByteArray = ByteArrayOutputStream().apply {
    write("GIF89a".toByteArray())
    writeShort(width)
    writeShort(height)
    write(byteArrayOf(0xF7.toByte(), 0, 0))
    repeat(PALETTE_SIZE) { frame ->
        val colour = literalGifColour(frame)
        write(Color.red(colour))
        write(Color.green(colour))
        write(Color.blue(colour))
    }
    write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B) + "NETSCAPE2.0".toByteArray() + byteArrayOf(3, 1, 0, 0, 0))
    repeat(frames) { frame ->
        write(byteArrayOf(0x21, 0xF9.toByte(), 4, 4))
        writeShort((LITERAL_GIF_FRAME_MS / MS_PER_CENTISECOND).toInt())
        write(byteArrayOf(0, 0, 0x2C))
        writeShort(0)
        writeShort(0)
        writeShort(width)
        writeShort(height)
        write(byteArrayOf(0, LZW_MIN_CODE_SIZE.toByte()))
        val data = literalLzw(frame % PALETTE_SIZE, width * height)
        for (start in data.indices step MAX_SUB_BLOCK) {
            val length = minOf(MAX_SUB_BLOCK, data.size - start)
            write(length)
            write(data, start, length)
        }
        write(0)
    }
    write(0x3B)
}.toByteArray()

private fun ByteArrayOutputStream.writeShort(value: Int) {
    write(value and 0xFF)
    write(value shr 8 and 0xFF)
}

private fun literalLzw(index: Int, pixels: Int): ByteArray {
    val out = ByteArrayOutputStream()
    var bits = 0L
    var count = 0
    fun code(value: Int) {
        bits = bits or (value.toLong() shl count)
        count += CODE_BITS
        while (count >= Byte.SIZE_BITS) {
            out.write((bits and 0xFF).toInt())
            bits = bits ushr Byte.SIZE_BITS
            count -= Byte.SIZE_BITS
        }
    }
    var remaining = pixels
    while (remaining > 0) {
        code(CLEAR_CODE)
        repeat(minOf(LITERAL_RUN, remaining)) { code(index) }
        remaining -= LITERAL_RUN
    }
    code(END_CODE)
    if (count > 0) out.write((bits and 0xFF).toInt())
    return out.toByteArray()
}
