package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GifFirstFramePrefixTest {
    @Test
    fun `the first-frame prefix appears only once frame 1 has fully arrived and decodes to exactly that frame (ADR 0231)`() {
        val bytes = randomGif(31, 50, 40, 4, 64, FrameOptions(localPalettes = true, interlaced = true, transparency = true)).encode()
        val input = ByteArrayGifInput(bytes)
        val firstAt = (0..bytes.size.toLong()).first { available ->
            input.watermark = available
            extractFirstGifFramePrefix(input, available) != null
        }
        input.watermark = firstAt
        val prefix = requireNotNull(extractFirstGifFramePrefix(input, firstAt))
        assertEquals(firstAt + 1, prefix.size.toLong())
        assertArrayEquals(bytes.copyOf(firstAt.toInt()), prefix.copyOf(firstAt.toInt()))
        assertEquals(0x3B.toByte(), prefix.last())
        val whole = decodeAll(bytes)
        assertEquals(whole.take(1), decodeAll(prefix))
        assertEquals(ImageIoReference.render(bytes).take(1), ImageIoReference.render(prefix))
        assertNull(extractFirstGifFramePrefix(input.also { it.watermark = firstAt - 1 }, firstAt - 1))
    }

    @Test
    fun `a finder fed a growing prefix answers at the same byte as a fresh scan and reads each byte about once (ADR 0231, 0235)`() {
        val bytes = randomGif(47, 120, 90, 3, 64, FrameOptions(localPalettes = true, interlaced = true)).encode()
        val oneShot = ByteArrayGifInput(bytes)
        val firstAt = (0..bytes.size.toLong()).first { available ->
            oneShot.watermark = available
            extractFirstGifFramePrefix(oneShot, available) != null
        }
        var bytesRead = 0L
        val growing = ByteArrayGifInput(bytes)
        val counted = GifInput { position, buffer, offset, length ->
            growing.read(position, buffer, offset, length).also { if (it > 0) bytesRead += it }
        }
        val finder = GifFirstFrameFinder(counted)

        val answers = (0..firstAt).map { available ->
            growing.watermark = available
            finder.advance(available)
        }

        assertTrue(answers.dropLast(1).all { it == null })
        assertArrayEquals(extractFirstGifFramePrefix(oneShot, firstAt), answers.last())
        assertTrue("read $bytesRead bytes for a $firstAt-byte frame", bytesRead <= 3 * firstAt)
    }

    @Test
    fun `a GIF that ends before any frame or whose first frame is too large fails with a typed reason (ADR 0231)`() {
        val bytes = randomGif(3, 20, 20, 2, 4, FrameOptions()).encode()
        val noFrames = bytes.copyOf(13 + 12) + byteArrayOf(0x3B)
        assertEquals(Reason.NO_FRAMES, runCatching { extractFirstGifFramePrefix(ByteArrayGifInput(noFrames), noFrames.size.toLong()) }.reason())
        assertEquals(Reason.LIMIT_EXCEEDED, runCatching { extractFirstGifFramePrefix(ByteArrayGifInput(bytes), bytes.size.toLong(), maxBytes = 40) }.reason())
        val endlessComment = bytes.copyOf(13 + 12) + byteArrayOf(0x21, 0xFE.toByte()) + ByteArray(256 * 20) { if (it % 256 == 0) 255.toByte() else 1 }
        assertEquals(Reason.LIMIT_EXCEEDED, runCatching { extractFirstGifFramePrefix(ByteArrayGifInput(endlessComment), endlessComment.size.toLong(), maxBytes = 1000) }.reason())
        assertNull(extractFirstGifFramePrefix(ByteArrayGifInput(endlessComment), 999, maxBytes = 1000))
    }

    private fun Result<*>.reason(): Reason? = (exceptionOrNull() as? GifDecodeException)?.reason
}

