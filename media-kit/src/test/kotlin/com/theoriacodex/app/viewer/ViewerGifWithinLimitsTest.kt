package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import com.theoriacodex.app.media.gif.GifLimits
import java.io.ByteArrayInputStream
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerGifWithinLimitsTest {
    private val valid = FixtureGif(
        4, 2,
        List(3) { index -> FixtureFrame(0, 0, 4, 2, ByteArray(8) { index.toByte() }, delayCentiseconds = 10) },
        globalPalette = intArrayOf(0xFF0000, 0x0000FF, 0x00FF00, 0xFFFFFF),
    ).encode()

    private fun read(bytes: ByteArray, limits: GifLimits = GifLimits(), sized: Boolean = true): ByteArray =
        readViewerGifWithinLimits(ByteArrayInputStream(bytes), bytes.size.toLong().takeIf { sized }, limits)

    private fun refusal(read: () -> ByteArray): Reason = assertThrows(GifDecodeException::class.java) { read() }.reason

    @Test
    fun `a GIF past the playback size, canvas or frame ceiling is refused, whether or not its size is known up front (ADR 0231)`() {
        val endless = object : InputStream() {
            override fun read(): Int = 0
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = length
        }
        val hugeCanvas = valid.copyOf().also { bytes -> (6..9).forEach { bytes[it] = 0xFF.toByte() } }

        assertEquals(Reason.LIMIT_EXCEEDED, refusal { readViewerGifWithinLimits(endless, MAX_VIEWER_GIF_BYTES + 1) })
        assertEquals(Reason.LIMIT_EXCEEDED, refusal { readViewerGifWithinLimits(endless, size = null) })
        assertEquals(Reason.LIMIT_EXCEEDED, refusal { read(hugeCanvas) })
        assertEquals(Reason.LIMIT_EXCEEDED, refusal { read(hugeCanvas, sized = false) })
        assertEquals(Reason.LIMIT_EXCEEDED, refusal { read(valid, GifLimits(maxFrames = 2)) })
    }

    @Test
    fun `a GIF whose walk cannot finish is refused, since what follows the stop was never held to the ceilings (ADR 0231)`() {
        val unknownBlockAfterLastFrame = valid.copyOf(valid.size - 1) + byteArrayOf(UNKNOWN_BLOCK, 0, 0, TRAILER)
        val hugeCanvasWithoutPalette = valid.copyOf(HEADER_BYTES).also { bytes -> (6..9).forEach { bytes[it] = 0xFF.toByte() } }
        val descriptorWithoutPalette = valid.copyOf(firstImageDescriptorEnd()).also { it[it.size - 1] = LOCAL_PALETTE_FLAG }

        assertEquals(Reason.CORRUPT, refusal { read(unknownBlockAfterLastFrame) })
        assertEquals(Reason.TRUNCATED, refusal { read(valid.copyOf(valid.size - 3)) })
        assertTrue(refusal { read(hugeCanvasWithoutPalette) } in setOf(Reason.TRUNCATED, Reason.LIMIT_EXCEEDED))
        assertTrue(refusal { read(descriptorWithoutPalette) } in setOf(Reason.TRUNCATED, Reason.LIMIT_EXCEEDED))
        assertEquals(Reason.NOT_A_GIF, refusal { read("PNG and not a GIF at all".toByteArray()) })
    }

    @Test
    fun `a valid GIF is read whole, whether or not its size is known up front (ADR 0231)`() {
        assertArrayEquals(valid, read(valid))
        assertArrayEquals(valid, read(valid, sized = false))
    }

    private fun firstImageDescriptorEnd(): Int =
        (HEADER_BYTES + PALETTE_BYTES until valid.size).first { valid[it] == IMAGE_SEPARATOR } + IMAGE_DESCRIPTOR_BYTES

    private companion object {
        const val UNKNOWN_BLOCK: Byte = 0x55
        const val TRAILER: Byte = 0x3B
        const val HEADER_BYTES = 13
        const val PALETTE_BYTES = 4 * 3
        const val IMAGE_DESCRIPTOR_BYTES = 10
        const val IMAGE_SEPARATOR: Byte = 0x2C
        const val LOCAL_PALETTE_FLAG: Byte = 0x87.toByte()
    }
}
