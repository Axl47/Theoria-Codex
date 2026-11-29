package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GifMalformedInputTest {
    private val valid = randomGif(13, 24, 18, 5, 16, FrameOptions(interlaced = true, transparency = true, disposals = listOf(0, 2, 3))).encode()

    private fun failure(bytes: ByteArray, limits: GifLimits = GifLimits()): Reason? = try {
        decodeAll(bytes, limits = limits)
        null
    } catch (error: GifDecodeException) {
        error.reason
    }

    @Test
    fun `corrupt structure fails with a typed reason (ADR 0231)`() {
        assertEquals(Reason.NOT_A_GIF, failure("PNG89a".toByteArray() + valid.copyOfRange(6, valid.size)))
        val header = valid.copyOfRange(0, 13 + 3 * 16)
        assertEquals(Reason.NO_FRAMES, failure(header + byteArrayOf(0x3B)))
        assertEquals(Reason.CORRUPT, failure(header + byteArrayOf(0x55)))
        assertEquals(Reason.CORRUPT, failure(tinyGif(byteArrayOf(0x44, 0x01), palette = false)))
        assertEquals(Reason.CORRUPT, failure(tinyGif(byteArrayOf(0xC4.toByte(), 0x01), frameSide = 2)))
        assertEquals(Reason.CORRUPT, failure(tinyGif(byteArrayOf(0x3C))))
        assertEquals(Reason.CORRUPT, failure(tinyGif(byteArrayOf(0x44, 0x01), minCodeSize = 9)))
        assertEquals(1, decodeAll(tinyGif(byteArrayOf(0x44, 0x01))).size)
    }

    @Test
    fun `LZW data that ends early, lacks an end code or overflows the frame keeps the pixels it decoded, like browsers (ADR 0231)`() {
        assertEquals(listOf(0), decodeAll(tinyGif(byteArrayOf())).single().pixels.toList())
        assertEquals(listOf(OPAQUE_GREY), decodeAll(tinyGif(byteArrayOf(0x04))).single().pixels.toList())
        assertEquals(listOf(OPAQUE_GREY), decodeAll(tinyGif(byteArrayOf(0x04, 0x00, 0x05))).single().pixels.toList())
        assertEquals(listOf(OPAQUE_GREY), decodeAll(tinyGif(byteArrayOf(0xC4.toByte(), 0x01))).single().pixels.toList())
    }

    private fun tinyGif(data: ByteArray, palette: Boolean = true, minCodeSize: Int = 2, frameSide: Int = 1): ByteArray =
        "GIF89a".toByteArray() +
            byteArrayOf(1, 0, 1, 0, if (palette) 0x81.toByte() else 0, 0, 0) +
            (if (palette) ByteArray(12) { 0x7F } else ByteArray(0)) +
            byteArrayOf(0x2C, 0, 0, 0, 0) +
            byteArrayOf(frameSide.toByte(), (frameSide shr 8).toByte(), frameSide.toByte(), (frameSide shr 8).toByte()) +
            byteArrayOf(0, minCodeSize.toByte()) +
            (if (data.isEmpty()) ByteArray(0) else byteArrayOf(data.size.toByte()) + data) +
            byteArrayOf(0, 0x3B)

    @Test
    fun `declared limits stop huge canvases and frame floods before they allocate (ADR 0231)`() {
        val huge = valid.copyOf().also { it[6] = 0xFF.toByte(); it[7] = 0xFF.toByte(); it[8] = 0xFF.toByte(); it[9] = 0xFF.toByte() }
        assertEquals(Reason.LIMIT_EXCEEDED, failure(huge))
        assertEquals(Reason.LIMIT_EXCEEDED, failure(valid, GifLimits(maxCanvasPixels = 24 * 18 - 1)))
        assertEquals(Reason.LIMIT_EXCEEDED, failure(tinyGif(byteArrayOf(0x44, 0x01), frameSide = 0xFFFF)))
        assertEquals(Reason.LIMIT_EXCEEDED, failure(valid, GifLimits(maxFrames = 4)))
        assertEquals(5, decodeAll(valid, limits = GifLimits(maxFrames = 5, maxSnapshotBytes = 0)).size)
    }

    @Test
    fun `a file that ends early stops at the last whole frame or fails as truncated, never past it (ADR 0231)`() {
        val frames = decodeAll(valid)
        for (end in 0 until valid.size) {
            val prefix = valid.copyOf(end)
            try {
                val partial = decodeAll(prefix)
                assertEquals(frames.take(partial.size), partial)
                assertTrue(partial.isNotEmpty())
            } catch (error: GifDecodeException) {
                assertTrue("$end: ${error.reason}", error.reason in setOf(Reason.TRUNCATED, Reason.NOT_A_GIF, Reason.NO_FRAMES))
            }
        }
    }

    @Test(timeout = 60_000)
    fun `seeded mutations of valid files decode or fail cleanly without hanging or crashing (ADR 0231)`() {
        val iterations = System.getenv("THEORIA_GIF_FUZZ_ITERATIONS")?.toInt() ?: DEFAULT_FUZZ_ITERATIONS
        val seeds = listOf(
            valid,
            randomGif(17, 16, 16, 4, 256, FrameOptions(localPalettes = true, interlaced = true), ClearPolicy.DEFERRED).encode(),
        )
        val random = Random(1234)
        val limits = GifLimits(maxCanvasPixels = 1 shl 20, maxFrames = 500, maxSnapshotBytes = 1L shl 20)
        repeat(iterations) { iteration ->
            val bytes = mutate(seeds[iteration % seeds.size], random)
            try {
                decodeAll(bytes, if (iteration % 3 == 0) randomChunks(iteration) else { _ -> bytes.size.toLong() }, limits)
                extractFirstGifFramePrefix(ByteArrayGifInput(bytes), bytes.size.toLong())
            } catch (_: GifDecodeException) {
                Unit
            } catch (error: Throwable) {
                fail("Iteration $iteration threw $error")
            }
        }
    }

    private fun mutate(source: ByteArray, random: Random): ByteArray {
        val bytes = source.copyOf()
        repeat(1 + random.nextInt(8)) {
            val at = random.nextInt(bytes.size)
            when (random.nextInt(3)) {
                0 -> bytes[at] = random.nextInt(256).toByte()
                1 -> bytes[at] = (bytes[at].toInt() xor (1 shl random.nextInt(8))).toByte()
                else -> bytes[at] = if (random.nextBoolean()) 0 else 0xFF.toByte()
            }
        }
        return if (random.nextInt(4) == 0) bytes.copyOf(random.nextInt(bytes.size)) else bytes
    }

    private companion object {
        const val DEFAULT_FUZZ_ITERATIONS = 400
        const val OPAQUE_GREY = 0xFF7F7F7F.toInt()
    }
}
