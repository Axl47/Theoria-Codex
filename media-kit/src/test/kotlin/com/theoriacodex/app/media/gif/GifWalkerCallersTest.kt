package com.theoriacodex.app.media.gif

import com.theoriacodex.app.media.GifDelayPatch
import com.theoriacodex.app.media.findTinyGifFrameDelays
import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import com.theoriacodex.app.media.patchTinyGifFrameDelays
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GifWalkerCallersTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `the delay patcher rewrites exactly the delays the decoder clamps and the decoded animation is unchanged (ADR 0230, 0231)`() {
        val bytes = fixture().encode()
        val file = gifFile(bytes)

        assertEquals(GifDelayPatch.PATCHED, patchTinyGifFrameDelays(file, writable = true))

        val patched = file.readBytes()
        assertEquals(DELAYS.map { if (it < 2) 10 else it }, delaysAt(patched, delayPositions(bytes)))
        assertEquals(decodeAll(bytes), decodeAll(patched))
        assertEquals(bytes.indices.filter { bytes[it] != patched[it] }, tinyDelayPositions(bytes).map(Long::toInt))
    }

    @Test
    fun `at every truncation the patcher finds the complete tiny delays and agrees with the first-frame prefix (ADR 0230, 0231)`() {
        val bytes = fixture().encode()
        val tiny = tinyDelayPositions(bytes)
        val input = ByteArrayGifInput(bytes)
        val frameOneEnd = (0..bytes.size.toLong()).first { extractFirstGifFramePrefix(input, it) != null }

        for (length in HEADER_BYTES + PALETTE_BYTES..bytes.size.toLong()) {
            assertEquals("cut at $length", tiny.filter { it + GCE_TAIL_BYTES <= length }, findTinyGifFrameDelays(input, length))
        }
        val prefix = requireNotNull(extractFirstGifFramePrefix(input, frameOneEnd))
        assertEquals(tiny.filter { it < frameOneEnd }, findTinyGifFrameDelays(ByteArrayGifInput(prefix), prefix.size.toLong()))
    }

    @Test
    fun `where the decoder rejects a block the patcher stops, keeps the delays before it and never throws (ADR 0230)`() {
        val bytes = fixture().encode()
        val tiny = tinyDelayPositions(bytes)
        val cut = (tiny[1] + GCE_TAIL_BYTES).toInt()
        val shortControl = bytes.copyOf(cut) + byteArrayOf(0x21, 0xF9.toByte(), 3, 0, 0, 0, 0) + bytes.copyOfRange(cut, bytes.size)
        val badCodeSize = bytes.copyOf().also { it[minCodeSizePosition(bytes, frame = 2)] = 9 }

        for (malformed in listOf(shortControl, badCodeSize)) {
            assertEquals(Reason.CORRUPT, runCatching { decodeAll(malformed) }.reason())
            val file = gifFile(malformed)
            assertEquals(GifDelayPatch.PATCHED, patchTinyGifFrameDelays(file, writable = true))
            val patched = file.readBytes()
            assertEquals(malformed.indices.filter { malformed[it] != patched[it] }, tiny.take(2).map(Long::toInt))
        }
    }

    @Test
    fun `the patcher leaves a graphic control alone unless it is exactly four bytes and terminated (ADR 0230)`() {
        val header = fixture().encode().copyOf(HEADER_BYTES + PALETTE_BYTES)
        val image = byteArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 0x01, 0)
        val longControl = header + byteArrayOf(0x21, 0xF9.toByte(), 5, 0, 1, 0, 0, 0, 0) + image + 0x3B
        val extraBlock = header + byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 1, 0, 0, 1, 7, 0) + image + 0x3B

        for (gif in listOf(longControl, extraBlock)) {
            assertEquals(listOf(100), decodeAll(gif).map { it.delayMs })
            val file = gifFile(gif)
            assertEquals(GifDelayPatch.CLEAN, patchTinyGifFrameDelays(file, writable = true))
            assertArrayEquals(gif, file.readBytes())
        }
    }

    @Test
    fun `a GIF that ends inside its screen descriptor or global colour table is refused like any non-GIF (ADR 0230)`() {
        val bytes = fixture().encode()

        for (length in listOf(12, HEADER_BYTES + PALETTE_BYTES - 1)) {
            val short = bytes.copyOf(length)
            assertNull(findTinyGifFrameDelays(ByteArrayGifInput(short), short.size.toLong()))
            assertEquals(GifDelayPatch.NOT_GIF, patchTinyGifFrameDelays(gifFile(short), writable = true))
        }
    }

    @Test
    fun `a graphic control ending on the read buffer's edge leaves the decoder's reads where they were (ADR 0230, 0231)`() {
        val plain = fixture().encode()
        val firstControl = graphicControlStarts(plain).first()
        val padding = comment(BUFFER_BYTES - GCE_BYTES + 1 - firstControl)
        val bytes = plain.copyOf(firstControl) + padding + plain.copyOfRange(firstControl, plain.size)
        val reads = mutableListOf<Long>()
        val source = ByteArrayGifInput(bytes)
        val decoder = streamingGifDecoder(GifInput { position, buffer, offset, length -> reads += position; source.read(position, buffer, offset, length) })

        while (decoder.advance(bytes.size.toLong(), inputComplete = true) != GifStep.End) Unit

        assertEquals(listOf(0L, BUFFER_BYTES.toLong()), reads)
        assertEquals(decodeAll(plain), decodeAll(bytes))
        assertEquals(tinyDelayPositions(plain).map { it + padding.size }, findTinyGifFrameDelays(ByteArrayGifInput(bytes), bytes.size.toLong()))
    }

    private fun fixture(): FixtureGif {
        val base = randomGif(17, 30, 24, DELAYS.size, 16, FrameOptions(interlaced = true, transparency = true))
        val frames = base.frames.mapIndexed { index, frame ->
            FixtureFrame(
                left = frame.left,
                top = frame.top,
                width = frame.width,
                height = frame.height,
                indices = frame.indices,
                localPalette = if (index % 2 == 1) IntArray(16) { it * 0x0F0F0F } else null,
                interlaced = frame.interlaced,
                transparentIndex = frame.transparentIndex,
                delayCentiseconds = DELAYS[index],
            )
        }
        return FixtureGif(base.width, base.height, frames, base.globalPalette, loopCount = 0, subBlockBytes = 37, extraBlocks = true)
    }

    private fun delayPositions(bytes: ByteArray): List<Long> = graphicControlStarts(bytes).map { it + 4L }

    private fun tinyDelayPositions(bytes: ByteArray): List<Long> = delayPositions(bytes).filterIndexed { index, _ -> DELAYS[index] < 2 }

    private fun graphicControlStarts(bytes: ByteArray): List<Int> =
        bytes.indices.filter { start ->
            start + GCE_BYTES < bytes.size && bytes[start] == 0x21.toByte() && bytes[start + 1] == 0xF9.toByte() &&
                bytes[start + 2] == 4.toByte() && bytes[start + 7] == 0.toByte() && bytes[start + GCE_BYTES] == 0x2C.toByte()
        }.also { assertEquals(DELAYS.size, it.size) }

    private fun minCodeSizePosition(bytes: ByteArray, frame: Int): Int {
        val descriptor = graphicControlStarts(bytes)[frame] + GCE_BYTES
        val packed = bytes[descriptor + 9].toInt()
        val palette = if (packed and 0x80 != 0) 3 * (2 shl (packed and 7)) else 0
        return descriptor + 10 + palette
    }

    private fun comment(size: Int): ByteArray {
        val payload = size - 3
        val blocks = generateSequence(payload) { it - 256 }.takeWhile { it > 0 }.map { minOf(it, 256) }.toMutableList()
        if (blocks.last() == 1) {
            blocks[blocks.size - 1] = 128
            blocks[blocks.size - 2] = 129
        }
        return byteArrayOf(0x21, 0xFE.toByte()) + blocks.flatMap { listOf((it - 1).toByte()) + List(it - 1) { 'c'.code.toByte() } } + 0
    }

    private fun delaysAt(bytes: ByteArray, positions: List<Long>): List<Int> =
        positions.map { (bytes[it.toInt()].toInt() and 0xFF) or ((bytes[it.toInt() + 1].toInt() and 0xFF) shl 8) }

    private fun gifFile(bytes: ByteArray): File = temporaryFolder.newFile().apply { writeBytes(bytes) }

    private fun Result<*>.reason(): Reason? = (exceptionOrNull() as? GifDecodeException)?.reason

    private companion object {
        val DELAYS = listOf(0, 1, 5, 0, 11, 2)
        const val HEADER_BYTES = 13
        const val PALETTE_BYTES = 48
        const val GCE_TAIL_BYTES = 4
        const val GCE_BYTES = 8
        const val BUFFER_BYTES = 64 * 1024
    }
}
