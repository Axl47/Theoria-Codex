package com.theoriacodex.app.media

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GifFrameDelaysTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `patching rewrites only delays under 20 ms to 100 ms and leaves every other byte alone (ADR 0230)`() {
        val fixture = tinyDelayGif()
        val file = temporaryFolder.newFile("tiny.gif").apply { writeBytes(fixture.bytes) }

        assertEquals(GifDelayPatch.PATCHED, patchTinyGifFrameDelays(file, writable = true))

        val expected = fixture.bytes.copyOf().also { bytes -> fixture.tinyDelayOffsets.forEach { bytes[it] = 10 } }
        assertArrayEquals(expected, file.readBytes())
        assertEquals(listOf(10, 10, 2, 10), delaysOf(file))
    }

    @Test
    fun `patching twice changes nothing the second time (ADR 0230)`() {
        val file = temporaryFolder.newFile("again.gif").apply { writeBytes(tinyDelayGif().bytes) }
        patchTinyGifFrameDelays(file, writable = true)
        val once = file.readBytes()

        assertEquals(GifDelayPatch.CLEAN, patchTinyGifFrameDelays(file, writable = true))

        assertArrayEquals(once, file.readBytes())
    }

    @Test
    fun `a file that may not be written reports it needs patching and stays untouched (ADR 0230)`() {
        val fixture = tinyDelayGif()
        val file = temporaryFolder.newFile("readonly.gif").apply { writeBytes(fixture.bytes) }

        assertEquals(GifDelayPatch.NEEDS_PATCH, patchTinyGifFrameDelays(file, writable = false))

        assertArrayEquals(fixture.bytes, file.readBytes())
    }

    @Test
    fun `a truncated GIF patches the frames it reaches and a non-GIF is refused (ADR 0230)`() {
        val fixture = tinyDelayGif()
        val cut = fixture.tinyDelayOffsets[1] + 4
        val truncated = temporaryFolder.newFile("cut.gif").apply { writeBytes(fixture.bytes.copyOf(cut)) }
        val other = temporaryFolder.newFile("other.png").apply { writeBytes(ByteArray(64) { 7 }) }

        assertEquals(GifDelayPatch.PATCHED, patchTinyGifFrameDelays(truncated, writable = true))
        assertEquals(10, truncated.readBytes()[fixture.tinyDelayOffsets[0]].toInt())
        assertEquals(10, truncated.readBytes()[fixture.tinyDelayOffsets[1]].toInt())
        assertEquals(GifDelayPatch.NOT_GIF, patchTinyGifFrameDelays(other, writable = true))
    }

    @Test
    fun `only GIFs inside the patchable directory are rewritten for file playback (ADR 0230)`() {
        val cache = temporaryFolder.newFolder("image_cache")
        val cached = File(cache, "key.1").apply { writeBytes(tinyDelayGif().bytes) }
        val userFile = temporaryFolder.newFile("saved.gif").apply { writeBytes(tinyDelayGif().bytes) }
        val clean = temporaryFolder.newFile("clean.gif").apply { writeBytes(tinyDelayGif(delays = listOf(5, 7)).bytes) }
        val prepared = PreparedGifFiles()

        assertTrue(prepared.prepare(cached, cache))
        assertFalse(prepared.prepare(userFile, cache))
        assertTrue(prepared.prepare(clean, cache))

        assertEquals(listOf(10, 10, 2, 10), delaysOf(cached))
        assertArrayEquals(tinyDelayGif().bytes, userFile.readBytes())
    }

    private fun delaysOf(file: File): List<Int> {
        val bytes = file.readBytes()
        return tinyDelayGif().allDelayOffsets.map { offset -> (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8) }
    }

    private class GifFixture(val bytes: ByteArray, val allDelayOffsets: List<Int>, val tinyDelayOffsets: List<Int>)

    private fun tinyDelayGif(delays: List<Int> = listOf(0, 1, 2, 0)): GifFixture {
        val out = ByteArrayOutputStream()
        val delayOffsets = mutableListOf<Int>()
        out.write("GIF89a".toByteArray())
        out.write(byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0))
        out.write(byteArrayOf(0, 0, 0, -1, -1, -1))
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(3, 1, 0, 0, 0))
        out.write(byteArrayOf(0x21, 0xFE.toByte(), 8, 0x00, 0x21, 0xF9.toByte(), 0x04, 0x00, 0x00, 0x00, 0x00, 0))
        delays.forEachIndexed { index, delay ->
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0))
            delayOffsets += out.size()
            out.write(byteArrayOf(delay.toByte(), (delay shr 8).toByte(), 0, 0))
            out.write(byteArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0))
            if (index == 1) {
                out.write(0x80)
                out.write(byteArrayOf(0, 0, 0, 9, 9, 9))
            } else {
                out.write(0)
            }
            out.write(byteArrayOf(2, 2, 0x44, 0x01, 0))
        }
        out.write(0x3B)
        return GifFixture(out.toByteArray(), delayOffsets, delayOffsets.filterIndexed { index, _ -> delays[index] < 2 })
    }
}
