package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifFrameRendererTest {
    @Test
    fun `renders the requested position and alternates between two buffers`() {
        val renderer = twoFrameRenderer()

        renderer.request(0)
        val red = awaitFrame(renderer, Color.RED)
        renderer.request(BLUE_MS)
        val blue = awaitFrame(renderer, Color.BLUE)
        renderer.request(0)
        val redAgain = awaitFrame(renderer, Color.RED)

        assertNotSame(red, blue)
        assertSame(red, redAgain)
        assertEquals(Color.BLUE, blue.getPixel(0, 0))
    }

    @Test
    fun `settles on the newest of several requests`() {
        val renderer = twoFrameRenderer()

        repeat(10) { renderer.request(if (it % 2 == 0) 0 else BLUE_MS) }
        renderer.request(BLUE_MS)

        awaitFrame(renderer, Color.BLUE)
    }

    @Test
    fun `close drops the frame and ignores renders still in flight`() {
        val renderer = twoFrameRenderer()
        renderer.request(0)
        awaitFrame(renderer, Color.RED)

        renderer.request(BLUE_MS)
        renderer.close()
        repeat(20) { idleMain(); Thread.sleep(5) }

        assertNull(renderer.frame)
    }

    @Test
    fun `the first shown frame times the GIF's first frame and a later frame at another position its first motion (ADR 0227)`() {
        var now = 0L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoTrace, demandedAtMs = 0L)
        val renderer = twoFrameRenderer(start)

        now = 10L
        renderer.request(BLUE_MS)
        awaitFrame(renderer, Color.BLUE)
        now = 20L
        renderer.request(0)
        awaitFrame(renderer, Color.RED)
        now = 30L
        renderer.request(BLUE_MS)
        awaitFrame(renderer, Color.BLUE)
        start.finish()

        val event = log.snapshot().single().event
        assertEquals(10L, event.firstFrameMs)
        assertEquals(20L, event.firstMotionMs)
    }

    private fun awaitFrame(renderer: ViewerGifFrameRenderer, color: Int): Bitmap {
        repeat(400) {
            idleMain()
            renderer.frame?.asAndroidBitmap()?.takeIf { it.getPixel(0, 0) == color }?.let { return it }
            Thread.sleep(5)
        }
        error("No frame of color ${Integer.toHexString(color)} was published")
    }

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    private fun twoFrameRenderer(start: MediaStart? = null) = ViewerGifFrameRenderer(4, 4, start) { canvas, positionMs ->
        canvas.drawColor(if (positionMs < 100) Color.RED else Color.BLUE)
    }

    private object NoTrace : MediaTraceWriter {
        override fun begin(name: String, cookie: Int) = Unit
        override fun end(name: String, cookie: Int) = Unit
        override fun endAbandoned(name: String, cookie: Int) = Unit
    }

    private companion object {
        const val BLUE_MS = 150
    }
}
