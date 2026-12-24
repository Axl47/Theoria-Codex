@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerSubtitleOverlayTest {
    @Test fun `dialogue rests the same distance above the bottom whatever its file format (ADR 0181)`() {
        val rests = listOf(vtt("Hello"), srt("Hello"), ssa("Hello"), ssa("{\\an1}Hello"), srt("{\\an2}Hello")).map { HEIGHT - inkOf(it).last }

        rests.forEach { rest -> assertTrue("rests at $rests", rest in HEIGHT * 4 / 100..HEIGHT * 65 / 1000) }
        assertTrue("rests at $rests", rests.max() - rests.min() <= 1)
    }

    @Test fun `controls lift dialogue without resizing it, and leave placed cues where their file puts them (ADR 0181)`() {
        val dialogue = vtt("Hello")
        val resting = inkOf(dialogue)
        val lifted = inkOf(dialogue, bottomCoverPx = 400f)
        assertTrue("ends at ${lifted.last}", lifted.last in HEIGHT - 440..HEIGHT - 400)
        assertEquals(resting.last - resting.first, lifted.last - lifted.first)

        val signs = listOf(vtt("Sign", settings = " line:80%"), vtt("Song", settings = " line:0"), ssa("{\\an8}Song"), ssa("{\\pos(300,1026)}Sign"))
        signs.forEach { assertEquals(inkOf(it), inkOf(it, bottomCoverPx = 400f)) }
        assertTrue(inkOf(signs.first()).first in HEIGHT * 8 / 10..HEIGHT * 85 / 100)
        assertTrue(inkOf(signs.last()).last in HEIGHT * 93 / 100..HEIGHT * 95 / 100)
    }

    @Test fun `two lines spoken at once stay stacked (ADR 0181)`() {
        val one = inkOf(vtt("Hello"))
        val both = inkOf(parse(MimeTypes.TEXT_VTT, "WEBVTT\n\n00:00.000 --> 00:05.000\nHello\n\n00:00.500 --> 00:05.000\nHello\n".toByteArray()))

        assertEquals(one.last, both.last)
        assertTrue(both.last - both.first > (one.last - one.first) * 3 / 2)
    }

    private fun inkOf(cues: List<Cue>, bottomCoverPx: Float = 0f): IntRange {
        val overlay = ViewerSubtitleOverlay(ApplicationProvider.getApplicationContext<Application>())
        overlay.sizePercent = 100
        overlay.bottomCoverPx = bottomCoverPx
        overlay.setCues(cues)
        overlay.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY))
        overlay.layout(0, 0, WIDTH, HEIGHT)
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).also { overlay.draw(Canvas(it)) }
        val pixels = IntArray(WIDTH * HEIGHT).also { bitmap.getPixels(it, 0, WIDTH, 0, 0, WIDTH, HEIGHT) }
        val rows = (0 until HEIGHT).filter { y -> (0 until WIDTH).any { x -> Color.alpha(pixels[y * WIDTH + x]) != 0 } }
        return rows.first()..rows.last()
    }

    private fun vtt(text: String, settings: String = "") =
        parse(MimeTypes.TEXT_VTT, "WEBVTT\n\n00:00.000 --> 00:05.000$settings\n$text\n".toByteArray())

    private fun srt(text: String) = parse(MimeTypes.APPLICATION_SUBRIP, "1\n00:00:00,000 --> 00:00:05,000\n$text\n".toByteArray())

    private fun ssa(text: String) = parse(
        MimeTypes.TEXT_SSA,
        """
        [Script Info]
        PlayResX: 1920
        PlayResY: 1080

        [V4+ Styles]
        Format: Name, Fontname, Fontsize, Alignment
        Style: Default,Arial,60,2

        [Events]
        Format: Start, End, Style, Text
        Dialogue: 0:00:00.00,0:00:05.00,Default,$text
        """.trimIndent().toByteArray(),
    )

    private fun parse(mimeType: String, bytes: ByteArray): List<Cue> =
        DefaultSubtitleParserFactory().create(Format.Builder().setSampleMimeType(mimeType).build())
            .parseToLegacySubtitle(bytes, 0, bytes.size)
            .getCues(1_000_000L)

    private companion object {
        const val WIDTH = 1920
        const val HEIGHT = 1080
    }
}
