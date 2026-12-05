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
    fun `a GIF whose structure the walk cannot finish is refused, since frames past that point were never held to the ceilings (ADR 0231)`() {
        val unknownBlockAfterLastFrame = valid.copyOf(valid.size - 1) + byteArrayOf(UNKNOWN_BLOCK, 0, 0, TRAILER)

        assertEquals(Reason.CORRUPT, refusal { read(unknownBlockAfterLastFrame) })
        assertEquals(Reason.NOT_A_GIF, refusal { read("PNG and not a GIF at all".toByteArray()) })
    }

    @Test
    fun `a valid GIF, and one that only ends early, is read whole, whether or not its size is known up front (ADR 0231)`() {
        val truncated = valid.copyOf(valid.size - 3)

        assertArrayEquals(valid, read(valid))
        assertArrayEquals(valid, read(valid, sized = false))
        assertArrayEquals(truncated, read(truncated))
    }

    private companion object {
        const val UNKNOWN_BLOCK: Byte = 0x55
        const val TRAILER: Byte = 0x3B
    }
}
