package com.theoriacodex.app.journeys

import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream

internal fun twoFrameWebp(): ByteArray = InstrumentationRegistry.getInstrumentation().context.assets
    .open("animated/two-frame.webp.b64").bufferedReader().use { it.readText() }.trim().let { Base64.decode(it, Base64.DEFAULT) }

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
