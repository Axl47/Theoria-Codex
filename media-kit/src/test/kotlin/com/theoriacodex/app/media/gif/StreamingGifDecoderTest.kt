package com.theoriacodex.app.media.gif

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingGifDecoderTest {
    private val features = mapOf(
        "disposal 0/1/2/3" to FrameOptions(disposals = listOf(0, 1, 2, 3)),
        "interlacing" to FrameOptions(interlaced = true),
        "local palettes" to FrameOptions(localPalettes = true),
        "transparency" to FrameOptions(transparency = true, disposals = listOf(1)),
        "everything" to FrameOptions(localPalettes = true, interlaced = true, transparency = true, disposals = listOf(0, 1, 2, 3)),
    )

    private fun fixtures(): List<Pair<String, ByteArray>> = features.entries.flatMap { (name, options) ->
        listOf(4, 16, 256).mapIndexed { variant, colors ->
            "$name, $colors colours" to randomGif(seed = name.hashCode() + variant, width = 37, height = 29, frames = 9, colors = colors, options = options).encode()
        }
    }

    @Test
    fun `whole-file, byte-by-byte and random-chunk decoding match ImageIO pixel for pixel (ADR 0231)`() {
        for ((name, bytes) in fixtures()) {
            val reference = ImageIoReference.render(bytes)
            assertEquals(name, reference, decodeAll(bytes))
            assertEquals("$name byte by byte", reference, decodeAll(bytes, byteByByte()))
            repeat(3) { seed -> assertEquals("$name chunks $seed", reference, decodeAll(bytes, randomChunks(seed))) }
        }
    }

    @Test
    fun `the decoder never reads past the committed watermark, even inside a sub-block or an LZW code (ADR 0231)`() {
        val bytes = randomGif(7, 64, 48, 6, 256, FrameOptions(interlaced = true, transparency = true)).encode()
        val input = ByteArrayGifInput(bytes)
        val decoder = streamingGifDecoder(input)
        var frames = 0
        for (available in 0..bytes.size.toLong()) {
            input.watermark = available
            while (true) {
                val step = decoder.advance(available, inputComplete = false)
                if (step is GifStep.Frame) frames += 1 else break
            }
        }
        assertEquals(6, frames)
        assertEquals(GifStep.End, decoder.advance(bytes.size.toLong(), inputComplete = true))
    }

    @Test
    fun `deferred clear codes and full code tables decode like ImageIO (ADR 0231)`() {
        for (policy in listOf(ClearPolicy.DEFERRED, ClearPolicy.NEVER, ClearPolicy.EARLY)) {
            for (colors in listOf(2, 256)) {
                val bytes = randomGif(11, 320, 240, 2, colors, FrameOptions(), policy).encode()
                val reference = ImageIoReference.render(bytes)
                assertEquals("$policy $colors", reference, decodeAll(bytes))
                assertEquals("$policy $colors", reference, decodeAll(bytes, randomChunks(5)))
            }
        }
    }

    @Test
    fun `interlaced frames of every height follow the four GIF passes, including the 2 to 4 rows ImageIO gets wrong (ADR 0231)`() {
        for (height in 1..12) {
            val random = Random(height)
            val palette = randomPalette(random, 256)
            val frame = FixtureFrame(0, 0, 7, height, patternIndices(random, 7, height, 256), interlaced = true)
            val bytes = FixtureGif(7, height, listOf(frame), globalPalette = palette).encode()
            val expected = frame.indices.map { GifBlockWalker.OPAQUE_BLACK or palette[it.toInt() and 0xFF] }
            assertEquals("height $height", expected, decodeAll(bytes, byteByByte()).single().pixels.toList())
            if (height !in IMAGE_IO_INTERLACE_QUIRK_HEIGHTS) assertEquals(ImageIoReference.render(bytes), decodeAll(bytes))
        }
    }

    @Test
    fun `GIF87a files without extensions decode (ADR 0231)`() {
        val random = Random(3)
        val gif = FixtureGif(
            width = 20,
            height = 10,
            frames = listOf(FixtureFrame(0, 0, 20, 10, patternIndices(random, 20, 10, 8), graphicControl = false)),
            globalPalette = randomPalette(random, 8),
            version = "87a",
        )
        val bytes = gif.encode()
        assertEquals(ImageIoReference.render(bytes), decodeAll(bytes))
    }

    @Test
    fun `delays of 10 ms or less play at 100 ms like browsers, and the loop count comes from NETSCAPE2_0 (ADR 0231)`() {
        val random = Random(1)
        val palette = randomPalette(random, 4)
        val delays = listOf(0, 1, 2, 5, 10)
        for (loop in listOf(null, 0, 3)) {
            val gif = FixtureGif(
                width = 4,
                height = 4,
                frames = delays.map { FixtureFrame(0, 0, 4, 4, patternIndices(random, 4, 4, 4), delayCentiseconds = it) },
                globalPalette = palette,
                loopCount = loop,
            )
            val bytes = gif.encode()
            val decoder = streamingGifDecoder(ByteArrayGifInput(bytes))
            val steps = generateSequence { decoder.advance(bytes.size.toLong(), inputComplete = true) }.takeWhile { it != GifStep.End }.toList()
            assertEquals(listOf(100, 100, 20, 50, 100), steps.map { (it as GifStep.Frame).delayMs })
            assertEquals(loop, decoder.loopCount)
            assertTrue(decoder.allFramesKnown)
        }
    }

    @Test
    fun `seeking to any decoded frame from the bounded snapshots renders the same canvas as playing through (ADR 0231)`() {
        val bytes = randomGif(21, 40, 30, 40, 16, FrameOptions(transparency = true, disposals = listOf(0, 1, 2, 3))).encode()
        val canvasBytes = 40L * 30 * Int.SIZE_BYTES
        val limits = GifLimits(maxSnapshotBytes = canvasBytes * 3)
        val played = decodeAll(bytes, limits = limits)
        val input = ByteArrayGifInput(bytes)
        val decoder = streamingGifDecoder(input, limits)
        while (decoder.advance(bytes.size.toLong(), inputComplete = true) != GifStep.End) Unit
        val random = Random(4)
        repeat(60) {
            val target = random.nextInt(played.size)
            decoder.seek(target)
            val step = decoder.advance(bytes.size.toLong(), inputComplete = true) as GifStep.Frame
            assertEquals(target, step.index)
            val pixels = IntArray(40 * 30).also(decoder::copyPixels)
            assertEquals(played[target], RenderedFrame(step.index, step.delayMs, pixels))
        }
        decoder.seek(0)
        val loop = generateSequence { decoder.advance(bytes.size.toLong(), inputComplete = true) }
            .takeWhile { it != GifStep.End }
            .map { step -> RenderedFrame((step as GifStep.Frame).index, step.delayMs, IntArray(40 * 30).also(decoder::copyPixels)) }
            .toList()
        assertEquals(played, loop)
    }

    @Test
    fun `seeking back while the file is still downloading resumes at the frontier without a gap (ADR 0231)`() {
        val bytes = randomGif(5, 30, 20, 12, 16, FrameOptions(disposals = listOf(0, 2, 3))).encode()
        val played = decodeAll(bytes)
        val input = ByteArrayGifInput(bytes)
        val decoder = streamingGifDecoder(input, GifLimits(maxSnapshotBytes = 30L * 20 * 4 * 2))
        val half = bytes.size / 2L
        input.watermark = half
        val early = generateSequence { decoder.advance(half, inputComplete = false) }.takeWhile { it is GifStep.Frame }.count()
        assertTrue(early in 1 until played.size)
        decoder.seek(early / 2)
        input.watermark = bytes.size.toLong()
        val rest = generateSequence { decoder.advance(bytes.size.toLong(), inputComplete = true) }
            .takeWhile { it != GifStep.End }
            .map { step -> RenderedFrame((step as GifStep.Frame).index, step.delayMs, IntArray(30 * 20).also(decoder::copyPixels)) }
            .toList()
        assertEquals(played.drop(early / 2), rest)
    }

    @Test
    fun `a forward seek keeps decoding from where the decoder is, including to frames not decoded yet, and matches playing through (ADR 0231, 0238)`() {
        val bytes = randomGif(17, 30, 20, 24, 16, FrameOptions(transparency = true, disposals = listOf(0, 1, 2, 3))).encode()
        val played = decodeAll(bytes)
        val input = ByteArrayGifInput(bytes)
        val decoder = streamingGifDecoder(input, GifLimits(maxSnapshotBytes = 30L * 20 * 4 * 2))
        val size = bytes.size.toLong()
        for (target in listOf(3, 9, 9, 15, 2, 20, 23)) {
            decoder.seek(target)
            val step = decoder.advance(size, inputComplete = true) as GifStep.Frame
            assertEquals(target, step.index)
            assertEquals(played[target], RenderedFrame(step.index, step.delayMs, IntArray(30 * 20).also(decoder::copyPixels)))
        }
        assertEquals(GifStep.End, decoder.advance(size, inputComplete = true))
    }

    @Test
    fun `a forward seek with no snapshot ahead keeps reading from the decoder's position instead of replaying from frame 1 (ADR 0231, 0238)`() {
        val bytes = randomGif(17, LARGE_WIDTH, LARGE_HEIGHT, LARGE_FRAMES, 256, FrameOptions()).encode()
        val played = decodeAll(bytes)
        assertTrue("${bytes.size} bytes", bytes.size > 4 * READ_WINDOW_BYTES)
        val source = ByteArrayGifInput(bytes)
        val reads = mutableListOf<Long>()
        val decoder = streamingGifDecoder(GifInput { position, buffer, offset, length -> source.read(position, buffer, offset, length).also { reads += position } }, GifLimits(maxSnapshotBytes = 0L))
        val size = bytes.size.toLong()
        decoder.seek(SEEN)
        assertEquals(SEEN, (decoder.advance(size, inputComplete = true) as GifStep.Frame).index)
        val reached = reads.max()
        reads.clear()

        decoder.seek(AHEAD)
        val step = decoder.advance(size, inputComplete = true) as GifStep.Frame

        assertEquals(played[AHEAD], RenderedFrame(step.index, step.delayMs, IntArray(LARGE_WIDTH * LARGE_HEIGHT).also(decoder::copyPixels)))
        assertTrue("reads $reads after reaching $reached", reads.isNotEmpty() && reads.all { it >= reached })
    }

    @Test
    fun `frames outside the canvas are clipped and a missing trailer ends at the last whole frame (ADR 0231)`() {
        val random = Random(9)
        val gif = FixtureGif(
            width = 10,
            height = 8,
            frames = listOf(
                FixtureFrame(0, 0, 10, 8, patternIndices(random, 10, 8, 4)),
                FixtureFrame(6, 5, 9, 7, patternIndices(random, 9, 7, 4), disposal = 2),
                FixtureFrame(12, 9, 3, 3, patternIndices(random, 3, 3, 4)),
            ),
            globalPalette = randomPalette(random, 4),
            trailer = false,
        )
        val frames = decodeAll(gif.encode())
        assertEquals(3, frames.size)
        val clipped = { index: Int -> index % 10 >= 6 && index / 10 >= 5 }
        assertEquals(frames[0].pixels.filterIndexed { index, _ -> !clipped(index) }, frames[1].pixels.filterIndexed { index, _ -> !clipped(index) })
        assertEquals(frames[1].pixels.mapIndexed { index, pixel -> if (clipped(index)) 0 else pixel }, frames[2].pixels.toList())
        assertNull(streamingGifDecoder(ByteArrayGifInput(gif.encode())).loopCount)
    }

    @Test
    fun `frameAt maps a playback position onto the decoded frames (ADR 0231)`() {
        val random = Random(2)
        val gif = FixtureGif(
            width = 2,
            height = 2,
            frames = listOf(3, 20, 5).map { FixtureFrame(0, 0, 2, 2, patternIndices(random, 2, 2, 2), delayCentiseconds = it) },
            globalPalette = randomPalette(random, 2),
        )
        val bytes = gif.encode()
        val decoder = streamingGifDecoder(ByteArrayGifInput(bytes))
        assertEquals(0, decoder.frameAt(0))
        while (decoder.advance(bytes.size.toLong(), inputComplete = true) != GifStep.End) Unit
        assertEquals(listOf(0, 0, 1, 1, 2, 2), listOf(0L, 29, 30, 229, 230, 10_000).map(decoder::frameAt))
    }

    private companion object {
        const val LARGE_WIDTH = 400
        const val LARGE_HEIGHT = 300
        const val LARGE_FRAMES = 40
        const val SEEN = 9
        const val AHEAD = 39
        const val READ_WINDOW_BYTES = 64 * 1024
    }
}
