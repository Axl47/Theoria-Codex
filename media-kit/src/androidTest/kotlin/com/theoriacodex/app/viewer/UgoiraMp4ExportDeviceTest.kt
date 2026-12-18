package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UgoiraMp4ExportDeviceTest {
    private val output = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "ugoira-export-device-test.mp4")

    @After fun deleteOutput() {
        output.delete()
    }

    @Test
    fun anExportHoldsEachFrameForItsDelayInItsOwnColours_adr_0300() {
        FileOutputStream(output).use { encodeUgoiraMp4({ borrow -> playback.frames.forEach(borrow) }, it.fd) }

        val expected = FRAMES.flatMap { (color, _, repeats) -> List(repeats) { color } }
        val times = sampleTimes()
        assertEquals(expected.size, times.size)
        times.forEachIndexed { index, time -> assertTrue("frame $index at $time us", abs(time - index * (1_000_000L / 30)) <= 100) }
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(output.path)
            fun metadata(key: Int) = requireNotNull(retriever.extractMetadata(key)).toInt()
            assertEquals(expected.size, metadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT))
            val durationMs = metadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            assertTrue("duration $durationMs", abs(durationMs - expected.size * 1_000 / 30) <= 5)
            expected.forEachIndexed { index, color ->
                val frame = requireNotNull(retriever.getFrameAtIndex(index))
                assertEquals(320 to 240, frame.width to frame.height)
                val shown = frame.getPixel(160, 120)
                val difference = listOf(Color::red, Color::green, Color::blue).maxOf { channel -> abs(channel(shown) - channel(color)) }
                assertTrue("frame $index shows ${shown.toHexString()}, not ${color.toHexString()}", difference <= COLOR_TOLERANCE)
            }
        }
    }

    @Test
    fun anExportCancelledWhileEncodingStops_adr_0300() {
        var checks = 0
        FileOutputStream(output).use { stream ->
            assertThrows(CancellationException::class.java) {
                encodeUgoiraMp4({ borrow -> playback.frames.forEach(borrow) }, stream.fd) { if (++checks == CANCELLED_CHECK) throw CancellationException("cancelled") }
            }
        }
        assertEquals(CANCELLED_CHECK, checks)
    }

    private val playback = UgoiraPlayback(
        FRAMES.map { (color, delayMs, _) ->
            UgoiraFrame(Bitmap.createBitmap(321, 241, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }, delayMs)
        },
    )

    private fun sampleTimes(): List<Long> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(output.path)
            assertEquals("video/avc", extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
            extractor.selectTrack(0)
            return buildList {
                while (extractor.sampleTime >= 0) {
                    add(extractor.sampleTime)
                    extractor.advance()
                }
            }
        } finally {
            extractor.release()
        }
    }

    private companion object {
        val FRAMES = listOf(
            Triple(Color.rgb(200, 40, 40), 100, 3),
            Triple(Color.rgb(40, 160, 60), 10, 1),
            Triple(Color.rgb(50, 60, 200), 1_000, 30),
            Triple(Color.rgb(220, 210, 60), 60, 2),
        )
        const val COLOR_TOLERANCE = 12
        const val CANCELLED_CHECK = 20
    }
}
