package com.theoriacodex.app.media

import com.theoriacodex.app.media.gif.ByteArrayGifInput
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.gif.GifBlockWalker
import com.theoriacodex.app.media.gif.GifToken
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
    fun `Movie's input gives every frame the time the streamed timeline gives it (ADR 0238)`() {
        val frames = listOf(20 to true, 0 to true, 0 to false, 1 to true, 0 to false).map { (delay, controlled) ->
            FixtureFrame(0, 0, 2, 2, ByteArray(4), delayCentiseconds = delay, graphicControl = controlled)
        }
        val source = FixtureGif(2, 2, frames, globalPalette = intArrayOf(0x00FF00, 0xFF0000)).encode()

        assertEquals(listOf(20, 10, 10, 10, 10), declaredDelays(retimeGifForMovie(source)).map { it.single() })
    }

    @Test
    fun `Movie's input follows the streamed timeline through long control blocks and repeated ones (ADR 0238)`() {
        val frames = List(2) { FixtureFrame(0, 0, 2, 2, ByteArray(4), delayCentiseconds = 7) }
        val plain = FixtureGif(2, 2, frames, globalPalette = intArrayOf(0x00FF00, 0xFF0000)).encode()
        val last = plain.indices.last { plain[it] == 0x21.toByte() && plain[it + 1] == 0xF9.toByte() }
        val earlier = byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 30, 0, 0, 0)
        val longAndZero = byteArrayOf(0x21, 0xF9.toByte(), 5, 0, 0, 0, 0, 0, 0)
        val source = plain.copyOf(last) + earlier + longAndZero + plain.copyOfRange(last + earlier.size, plain.size)

        assertEquals(listOf(listOf(7), listOf(10, 10)), declaredDelays(retimeGifForMovie(source)))
    }

    @Test
    fun `Movie's input is the file itself for a still, and when every frame already has an honoured delay (ADR 0238)`() {
        val timed = tinyDelayGif(delays = listOf(5, 7)).bytes
        val still = FixtureGif(2, 2, listOf(FixtureFrame(0, 0, 2, 2, ByteArray(4), graphicControl = false)), intArrayOf(0, 1)).encode()

        assertArrayEquals(timed.copyOf(), retimeGifForMovie(timed))
        assertArrayEquals(still.copyOf(), retimeGifForMovie(still))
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

    @Test
    fun `a second preparer that starts at any point of another's patch leaves every delay patched before it returns (ADR 0230, 0235)`() {
        val cache = temporaryFolder.newFolder("media-spool")
        val tiny = tinyDelayGif().tinyDelayOffsets
        (0..tiny.size).forEach { writtenByFirst ->
            val file = File(cache, "key$writtenByFirst").apply {
                writeBytes(tinyDelayGif().bytes.also { bytes -> tiny.take(writtenByFirst).forEach { bytes[it] = 10 } })
            }

            assertTrue(PreparedGifFiles().prepare(file, cache))

            assertEquals(listOf(10, 10, 2, 10), delaysOf(file))
        }
    }

    @Test
    fun `two preparers racing on one file both report file playback and leave it fully patched (ADR 0230, 0235)`() {
        val cache = temporaryFolder.newFolder("race")
        repeat(RACE_ROUNDS) { round ->
            val file = File(cache, "key$round").apply { writeBytes(tinyDelayGif().bytes) }
            val barrier = CyclicBarrier(2)
            val results = List(2) { Executors.newSingleThreadExecutor() }.map { executor ->
                executor.submit<Boolean> { barrier.await(); PreparedGifFiles().prepare(file, cache) }.also { executor.shutdown() }
            }.map { it.get(RACE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }

            assertEquals(listOf(true, true), results)
            assertEquals(listOf(10, 10, 2, 10), delaysOf(file))
        }
    }

    @Test
    fun `one caller patches a completed file while a second waits for it and then finds it prepared (ADR 0230, 0235)`() {
        val cache = temporaryFolder.newFolder("serial")
        val file = File(cache, "key").apply { writeBytes(tinyDelayGif().bytes) }
        val patches = AtomicInteger()
        val inside = CountDownLatch(2)
        val prepared = PreparedGifFiles { target, writable ->
            patches.incrementAndGet()
            inside.countDown()
            inside.await(OVERLAP_WAIT_MS, TimeUnit.MILLISECONDS)
            patchTinyGifFrameDelays(target, writable)
        }
        val barrier = CyclicBarrier(2)
        val results = List(2) { Executors.newSingleThreadExecutor() }.map { executor ->
            executor.submit<Boolean> { barrier.await(); prepared.prepare(file, cache) }.also { executor.shutdown() }
        }.map { it.get(RACE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }

        assertEquals(listOf(true, true), results)
        assertEquals(1, patches.get())
        assertEquals(listOf(10, 10, 2, 10), delaysOf(file))
    }

    private fun declaredDelays(bytes: ByteArray): List<List<Int>> {
        val walker = GifBlockWalker(ByteArrayGifInput(bytes))
        val frames = mutableListOf<List<Int>>()
        var delays = emptyList<Int>()
        while (true) {
            when (walker.next(bytes.size.toLong())) {
                GifToken.GRAPHIC_CONTROL -> delays = delays + walker.delayCentiseconds
                GifToken.IMAGE -> frames.add(delays).also { delays = emptyList() }
                GifToken.TRAILER -> return frames
                GifToken.NEED_DATA -> error("The GIF ends before its trailer")
                else -> Unit
            }
        }
    }

    private fun delaysOf(file: File): List<Int> {
        val bytes = file.readBytes()
        return tinyDelayGif().allDelayOffsets.map { offset -> (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8) }
    }

    private companion object {
        const val RACE_ROUNDS = 50
        const val RACE_TIMEOUT_SECONDS = 10L
        const val OVERLAP_WAIT_MS = 2_000L
    }
}

internal class GifFixture(val bytes: ByteArray, val allDelayOffsets: List<Int>, val tinyDelayOffsets: List<Int>)

internal fun tinyDelayGif(delays: List<Int> = listOf(0, 1, 2, 0)): GifFixture {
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
