package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifDecodeException.Reason
import com.theoriacodex.app.media.gif.GifLimits
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalViewerGifTest {
    @get:Rule val temporary = TemporaryFolder()

    private val valid = FixtureGif(
        4, 2,
        List(3) { index -> FixtureFrame(0, 0, 4, 2, ByteArray(8) { index.toByte() }, delayCentiseconds = 10) },
        globalPalette = intArrayOf(0xFF0000, 0x0000FF, 0x00FF00, 0xFFFFFF),
    ).encode()

    private fun read(file: File, limits: GifLimits = GifLimits()): ByteArray =
        RandomAccessFile(file, "r").channel.use { readViewerGifWithinLimits(it, limits) }

    private fun read(bytes: ByteArray, limits: GifLimits = GifLimits()): ByteArray = read(temporary.newFile().apply { writeBytes(bytes) }, limits)

    private fun refusal(read: () -> ByteArray): Reason = assertThrows(GifDecodeException::class.java) { read() }.reason

    @Test
    fun `a local GIF past the playback size, canvas or frame ceiling is refused (ADR 0231)`() {
        val oversized = temporary.newFile().also { file -> RandomAccessFile(file, "rw").use { it.setLength(MAX_VIEWER_GIF_BYTES + 1) } }
        val hugeCanvas = valid.copyOf().also { bytes -> (6..9).forEach { bytes[it] = 0xFF.toByte() } }

        assertEquals(Reason.LIMIT_EXCEEDED, refusal { read(oversized) })
        assertEquals(Reason.LIMIT_EXCEEDED, refusal { read(hugeCanvas) })
        assertEquals(Reason.LIMIT_EXCEEDED, refusal { read(valid, GifLimits(maxFrames = 2)) })
    }

    @Test
    fun `a valid local GIF, and one only Movie's leniency may play, is read whole (ADR 0231)`() {
        val truncated = valid.copyOf(valid.size - 3)

        assertArrayEquals(valid, read(valid))
        assertArrayEquals(truncated, read(truncated))
    }
}
