package com.theoriacodex.app.media.gif

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GifFrameIndexTest {
    @Test
    fun `the index lists exactly the frames whose bytes have arrived, with the decoder's clamped delays, without reading past the watermark (ADR 0238)`() {
        val bytes = randomGif(31, 40, 30, 14, 64, FrameOptions(interlaced = true, transparency = true, disposals = listOf(0, 2, 3))).encode()
        val played = decodeAll(bytes)
        val input = ByteArrayGifInput(bytes)
        val index = GifFrameIndex(input)
        var arrivedFrames = 0
        for (available in 0..bytes.size.toLong()) {
            input.watermark = available
            val timeline = index.advance(available, inputComplete = available == bytes.size.toLong())
            assertTrue(timeline.frameCount >= arrivedFrames)
            arrivedFrames = timeline.frameCount
            assertTrue(timeline.indexedBytes <= available)
            if (available % DECODER_CHECK_STRIDE == 0L) assertEquals(decodableFrames(bytes, available), timeline.frameCount)
        }
        val timeline = index.advance(bytes.size.toLong(), inputComplete = true)
        assertTrue(timeline.complete)
        assertEquals(played.size, timeline.frameCount)
        assertEquals(played.runningFold(0L) { end, frame -> end + frame.delayMs }.drop(1), List(played.size) { timeline.frameEndMs(it) })
        assertEquals(40, timeline.width)
        assertEquals(0, timeline.loopCount)
    }

    @Test
    fun `the loop count as written and a clamped delay are read from a file that arrives in pieces (ADR 0231, 0238)`() {
        val random = Random(2)
        val palette = randomPalette(random, 4)
        val frames = listOf(0, 1, 5).map { delay -> FixtureFrame(0, 0, 4, 4, patternIndices(random, 4, 4, 4), delayCentiseconds = delay) }
        for (loop in listOf(null, 0, 3)) {
            val bytes = FixtureGif(4, 4, frames, globalPalette = palette, loopCount = loop).encode()
            val input = ByteArrayGifInput(bytes)
            val index = GifFrameIndex(input)
            input.watermark = 0L
            val empty = index.advance(0L, inputComplete = false)
            assertNull(empty.loopCount)
            assertEquals(0, empty.frameAt(0L))
            val chunks = randomChunks(7)
            var available = 0L
            var timeline = empty
            while (!timeline.complete) {
                available = minOf(bytes.size.toLong(), chunks(available))
                input.watermark = available
                timeline = index.advance(available, available == bytes.size.toLong())
            }
            assertEquals(loop, timeline.loopCount)
            assertEquals(listOf(100L, 200L, 250L), List(3) { timeline.frameEndMs(it) })
            assertEquals(listOf(0, 0, 1, 1, 2, 2), listOf(0L, 99L, 100L, 199L, 200L, 9_999L).map(timeline::frameAt))
        }
    }

    @Test
    fun `a file that ends at a frame boundary without a trailer is complete, one that ends inside a block fails, and a corrupt block fails (ADR 0238)`() {
        val gif = randomGif(3, 10, 10, 4, 4, FrameOptions())
        val bytes = FixtureGif(gif.width, gif.height, gif.frames, gif.globalPalette, gif.loopCount, trailer = false).encode()
        assertTrue(GifFrameIndex(ByteArrayGifInput(bytes)).advance(bytes.size.toLong(), inputComplete = true).complete)

        val cut = bytes.copyOf(bytes.size - 3)
        assertEquals(
            GifDecodeException.Reason.TRUNCATED,
            assertThrows(GifDecodeException::class.java) { GifFrameIndex(ByteArrayGifInput(cut)).advance(cut.size.toLong(), inputComplete = true) }.reason,
        )

        val corrupt = bytes.copyOf().also { it[frameEnd(bytes, 0)] = 0x55 }
        assertEquals(
            GifDecodeException.Reason.CORRUPT,
            assertThrows(GifDecodeException::class.java) { GifFrameIndex(ByteArrayGifInput(corrupt)).advance(corrupt.size.toLong(), inputComplete = false) }.reason,
        )
    }

    @Test
    fun `a walk limited to a frame count reads the canvas size and stops after that many frames (ADR 0238)`() {
        val bytes = randomGif(8, 12, 9, 3, 4, FrameOptions()).encode()
        val input = ByteArrayGifInput(bytes)
        val index = GifFrameIndex(input)

        val timeline = index.advance(bytes.size.toLong(), inputComplete = true, frameLimit = 0)

        assertTrue(index.hasHeader)
        assertEquals(12, timeline.width)
        assertEquals(0, timeline.frameCount)
        assertFalse(timeline.complete)
        assertEquals(1, index.advance(bytes.size.toLong(), inputComplete = true, frameLimit = 1).frameCount)
        assertEquals(3, index.advance(bytes.size.toLong(), inputComplete = true).frameCount)
    }

    private fun decodableFrames(bytes: ByteArray, available: Long): Int {
        val decoder = streamingGifDecoder(ByteArrayGifInput(bytes).apply { watermark = available })
        return generateSequence { decoder.advance(available, inputComplete = false) }.takeWhile { it is GifStep.Frame }.count()
    }

    private fun frameEnd(bytes: ByteArray, frame: Int): Int {
        val index = GifFrameIndex(ByteArrayGifInput(bytes))
        var available = 0L
        while (index.advance(available, false).frameCount <= frame) available += 1
        return available.toInt()
    }

    private companion object {
        const val DECODER_CHECK_STRIDE = 13L
    }
}
