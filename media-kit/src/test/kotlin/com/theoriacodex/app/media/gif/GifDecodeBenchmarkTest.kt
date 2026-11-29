package com.theoriacodex.app.media.gif

import java.io.File
import kotlin.random.Random
import org.junit.Assume.assumeTrue
import org.junit.Test

class GifDecodeBenchmarkTest {
    private class Case(val name: String, val width: Int, val height: Int, val frames: Int)

    @Test
    fun `decode throughput in MB per second of compressed input`() {
        assumeTrue("Set THEORIA_GIF_BENCH=1 to run the GIF decoder benchmark", System.getenv("THEORIA_GIF_BENCH") == "1")
        val cases = listOf(Case("small frames", 320, 240, 400), Case("large frames", 1280, 720, 48))
        val report = cases.joinToString("\n") { measure(it) }
        File("build/reports").mkdirs()
        File("build/reports/gif-decoder-benchmark.txt").writeText(report + "\n")
        println(report)
    }

    private fun measure(case: Case): String {
        val bytes = filmGif(case)
        val pixels = IntArray(case.width * case.height)
        val timings = List(WARMUP_RUNS + MEASURED_RUNS) {
            val started = System.nanoTime()
            val decoder = streamingGifDecoder(ByteArrayGifInput(bytes))
            var frames = 0
            while (decoder.advance(bytes.size.toLong(), inputComplete = true) is GifStep.Frame) {
                decoder.copyPixels(pixels)
                frames += 1
            }
            check(frames == case.frames)
            System.nanoTime() - started
        }.drop(WARMUP_RUNS).sorted()
        val seconds = timings[timings.size / 2] / NANOS_PER_SECOND
        val megabytes = bytes.size / BYTES_PER_MEGABYTE
        val megapixels = case.width.toDouble() * case.height * case.frames / PIXELS_PER_MEGAPIXEL
        return "%s %dx%d x%d: %.1f MB compressed, median of %d runs %.3f s, %.1f MB/s, %.0f frames/s, %.1f MP/s".format(
            case.name, case.width, case.height, case.frames, megabytes, MEASURED_RUNS, seconds,
            megabytes / seconds, case.frames / seconds, megapixels / seconds,
        )
    }

    private fun filmGif(case: Case): ByteArray {
        val random = Random(case.width)
        val frames = List(case.frames) { index ->
            val indices = ByteArray(case.width * case.height)
            for (y in 0 until case.height) {
                for (x in 0 until case.width) {
                    val shade = (x + y + index * 3) / 4 + if (random.nextInt(3) == 0) random.nextInt(6) else 0
                    indices[y * case.width + x] = (shade and 0xFF).toByte()
                }
            }
            FixtureFrame(0, 0, case.width, case.height, indices, delayCentiseconds = 4)
        }
        return FixtureGif(case.width, case.height, frames, globalPalette = randomPalette(random, 256), loopCount = 0).encode()
    }

    private companion object {
        const val WARMUP_RUNS = 3
        const val MEASURED_RUNS = 7
        const val NANOS_PER_SECOND = 1e9
        const val BYTES_PER_MEGABYTE = 1024.0 * 1024.0
        const val PIXELS_PER_MEGAPIXEL = 1e6
    }
}
