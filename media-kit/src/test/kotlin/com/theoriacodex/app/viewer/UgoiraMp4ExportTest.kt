package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowCloseGuard

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UgoiraMp4ExportTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun setUp() {
        ShadowCloseGuard.reset()
    }

    @Test fun `cancelled export stops before encoding a frame and releases its muxer`() {
        val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val playback = UgoiraPlayback(listOf(UgoiraFrame(bitmap, 50), UgoiraFrame(bitmap, 50)))
        var checks = 0
        val result = FileOutputStream(temp.newFile("cancelled.mp4")).use { stream ->
            runCatching { encodeUgoiraMp4({ borrow -> playback.frames.forEach(borrow) }, stream.fd) { checks++; throw CancellationException("cancelled") } }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, checks)
        assertEquals(emptyList<Throwable>(), ShadowCloseGuard.getErrors())
    }

    @Test fun `planar and interleaved encoder layouts get limited range BT 601 and keep their padding (ADR 0300)`() {
        val width = 48
        val height = 36
        val random = Random(7)
        val corners = List(8) { bits -> (if (bits and 4 != 0) 0xFF0000 else 0) or (if (bits and 2 != 0) 0xFF00 else 0) or (if (bits and 1 != 0) 0xFF else 0) }
        val argb = IntArray(width * height) { index -> (corners.getOrNull(index / 2) ?: random.nextInt()) or (0xFF shl 24) }
        val frame = UgoiraYuvFrame(width, height).apply { convert(argb) }
        val rowStride = width + 16
        val chromaStart = rowStride * height
        val size = chromaStart * 2

        val planar = ByteBuffer.allocateDirect(size)
        val interleaved = ByteBuffer.allocateDirect(size)
        val expectedPlanar = ByteArray(size)
        val expectedInterleaved = ByteArray(size)
        val layouts = listOf(
            Triple(planar, expectedPlanar, listOf(Layout(0, rowStride, 1), Layout(chromaStart, rowStride / 2, 1), Layout(chromaStart * 5 / 4, rowStride / 2, 1))),
            Triple(interleaved, expectedInterleaved, listOf(Layout(0, rowStride, 1), Layout(chromaStart, rowStride, 2), Layout(chromaStart + 1, rowStride, 2))),
        )
        layouts.forEach { (target, expected, planes) ->
            repeat(size) { target.put(it, PADDING); expected[it] = PADDING }
            frame.planes.zip(planes).forEachIndexed { index, (plane, layout) ->
                val scale = if (index == 0) 1 else 2
                val length = (height / scale - 1) * layout.rowStride + (width / scale - 1) * layout.pixelStride + 1
                plane.copyTo(target.slice(layout.start, length), layout.rowStride, layout.pixelStride)
            }
            for (y in 0 until height) for (x in 0 until width) {
                val (luma, u, v) = limitedRangeBt601(argb[y * width + x])
                planes[0].let { expected[it.start + y * it.rowStride + x] = luma }
                if (y % 2 == 0 && x % 2 == 0) {
                    planes[1].let { expected[it.start + y / 2 * it.rowStride + x / 2 * it.pixelStride] = u }
                    planes[2].let { expected[it.start + y / 2 * it.rowStride + x / 2 * it.pixelStride] = v }
                }
            }
            assertArrayEquals(expected, ByteArray(size, target::get))
        }
    }

    private fun limitedRangeBt601(color: Int): List<Byte> {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return listOf(
            ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16,
            ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128,
            ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128,
        ).map { it.coerceIn(0, 255).toByte() }
    }

    private class Layout(val start: Int, val rowStride: Int, val pixelStride: Int)

    private companion object {
        const val PADDING: Byte = 0x5A
    }
}
