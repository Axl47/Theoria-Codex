package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import coil.decode.DataSource
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
    fun `the first shown frame times the GIF's first frame and the first changed frame its first motion (ADR 0227)`() {
        var now = 0L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoMediaTrace, demandedAtMs = 0L)
        val renderer = twoFrameRenderer(start)

        now = 10L
        renderer.request(BLUE_MS)
        awaitFrame(renderer, Color.BLUE)
        now = 20L
        val held = renderer.frame
        renderer.request(BLUE_MS + 10)
        awaitNewFrame(renderer, held)
        now = 30L
        renderer.request(0)
        awaitFrame(renderer, Color.RED)
        start.finish()

        val event = log.snapshot().single().event
        assertEquals(10L, event.firstFrameMs)
        assertEquals(30L, event.firstMotionMs)
    }

    @Test
    fun `a first frame drawn while the file is still arriving is timed once as a prefix frame, and one drawn from a complete file is not (ADR 0227, 0235)`() {
        var now = 0L
        val log = MediaTimingLog()
        listOf(true, false).forEach { partial ->
            val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoMediaTrace, demandedAtMs = 0L)
            val renderer = ViewerGifFrameRenderer(4, 4, ViewerGifDisplay(start), partial = { partial }) { bitmap, positionMs ->
                bitmap.eraseColor(if (positionMs < 100) Color.RED else Color.BLUE)
                true
            }
            now = 40L
            renderer.request(0)
            awaitFrame(renderer, Color.RED)
            now = 90L
            renderer.request(BLUE_MS)
            awaitFrame(renderer, Color.BLUE)
            start.finish()
            renderer.close()
        }

        val (streaming, complete) = log.snapshot().map { it.event }
        assertEquals(40L, streaming.firstFrameMs)
        assertEquals(true, streaming.prefixFrame)
        assertEquals(90L, streaming.firstMotionMs)
        assertEquals(40L, complete.firstFrameMs)
        assertNotEquals(true, complete.prefixFrame)
    }

    @Test
    fun `a frame that cannot be drawn yet is retried on refresh, and positions inside one frame draw it once (ADR 0169, 0238)`() {
        val ready = AtomicBoolean(false)
        val draws = AtomicInteger()
        val renderer = ViewerGifFrameRenderer(4, 4, null, frameAt = { it / FRAME_MS }) { bitmap, frame ->
            draws.incrementAndGet()
            if (!ready.get()) null else true.also { bitmap.eraseColor(if (frame == 0) Color.RED else Color.BLUE) }
        }

        renderer.request(0)
        repeat(400) { if (draws.get() == 0) Thread.sleep(5) }
        idleMain()
        assertEquals(1, draws.get())
        assertNull(renderer.frame)
        ready.set(true)
        renderer.refresh()
        awaitFrame(renderer, Color.RED)
        renderer.request(FRAME_MS / 2)
        renderer.request(FRAME_MS - 1)
        repeat(20) { idleMain(); Thread.sleep(5) }
        assertEquals(2, draws.get())
        renderer.request(FRAME_MS)
        awaitFrame(renderer, Color.BLUE)
        assertEquals(3, draws.get())
    }

    @Test
    fun `a stopped player serving its held frame for later positions records no first motion (ADR 0227, 0238)`() {
        var now = 0L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoMediaTrace, demandedAtMs = 0L)
        val held = 1
        val renderer = ViewerGifFrameRenderer(4, 4, ViewerGifDisplay(start), frameAt = { it / FRAME_MS }, drawFrame = drawnFrameChanges { bitmap, _ ->
            bitmap.eraseColor(Color.RED)
            held
        })

        now = 10L
        renderer.request(0)
        awaitFrame(renderer, Color.RED)
        val first = renderer.frame
        now = 20L
        renderer.request(FRAME_MS * 2)
        awaitNewFrame(renderer, first)
        start.finish()

        val event = log.snapshot().single().event
        assertEquals(10L, event.firstFrameMs)
        assertNull(event.firstMotionMs)
    }

    @Test
    fun `only a main renderer writes the display record, tagged with its candidate and transfer, and a preview renderer writes nothing (ADR 0238)`() {
        val display = ViewerGifDisplay(null)
        val shown = ViewerGifSource(1L, 1L)
        val main = ViewerGifFrameRenderer(4, 4, display, shown) { bitmap, _ -> bitmap.eraseColor(Color.RED); true }
        val preview = ViewerGifFrameRenderer(4, 4) { bitmap, _ -> bitmap.eraseColor(Color.BLUE); true }

        assertNull(display.frameFor(shown))
        main.request(0)
        val red = awaitFrame(main, Color.RED)
        preview.request(0)
        awaitFrame(preview, Color.BLUE)

        assertSame(red, display.frameFor(shown)?.asAndroidBitmap())
        assertNull(display.frameFor(ViewerGifSource(1L, 2L)))
        assertNull(display.frameFor(ViewerGifSource(2L, 1L)))
        assertNull(display.frameFor(null))
    }

    @Test
    fun `a decoder that takes over a shown frame records no first motion with its own first frame, only with its first changed one (ADR 0227, 0238)`() {
        var now = 0L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoMediaTrace, demandedAtMs = 0L)
        val display = ViewerGifDisplay(start)
        val source = ViewerGifSource(1L, 1L)
        val streamed = ViewerGifFrameRenderer(4, 4, display, source) { bitmap, _ -> bitmap.eraseColor(Color.GREEN); true }
        var drawn: Int? = null
        val movie = ViewerGifFrameRenderer(4, 4, display, source) { bitmap, positionMs ->
            val color = if (positionMs < FRAME_MS) Color.RED else Color.BLUE
            bitmap.eraseColor(color)
            (color != drawn).also { drawn = color }
        }

        now = 10L
        streamed.request(0)
        awaitFrame(streamed, Color.GREEN)
        streamed.close()
        now = 20L
        movie.request(0)
        awaitFrame(movie, Color.RED)
        assertSame(movie.frame, display.frameFor(source))
        now = 30L
        movie.request(BLUE_MS)
        awaitFrame(movie, Color.BLUE)
        start.finish()

        val event = log.snapshot().single().event
        assertEquals(10L, event.firstFrameMs)
        assertEquals(30L, event.firstMotionMs)
    }

    private fun awaitNewFrame(renderer: ViewerGifFrameRenderer, previous: Any?) {
        repeat(400) {
            idleMain()
            if (renderer.frame.let { it != null && it !== previous }) return
            Thread.sleep(5)
        }
        error("No new frame was published")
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

    private fun twoFrameRenderer(start: MediaStart? = null): ViewerGifFrameRenderer {
        var drawn: Int? = null
        return ViewerGifFrameRenderer(4, 4, start?.let(::ViewerGifDisplay)) { bitmap, positionMs ->
            val color = if (positionMs < 100) Color.RED else Color.BLUE
            bitmap.eraseColor(color)
            (color != drawn).also { drawn = color }
        }
    }

    @Test
    fun `the Coil fallback that shows the GIF takes the start path from where its bytes came, over a failed attempt's (ADR 0227, 0235)`() {
        val log = MediaTimingLog()
        listOf(DataSource.DISK, DataSource.NETWORK).forEach { source ->
            MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { 0L }, log = log, trace = NoMediaTrace, demandedAtMs = 0L).apply {
                path = MediaStartPath.NETWORK
                fallbackShown(source)
                finish()
            }
        }

        assertEquals(listOf(MediaStartPath.CACHE, MediaStartPath.NETWORK), log.snapshot().map { it.event.path })
        assertEquals(listOf(0L, 0L), log.snapshot().map { it.event.firstFrameMs })
    }

    @Test
    fun `a Coil fallback shown from the network and replayed from cache keeps the network path it was timed on (ADR 0227, 0235)`() {
        var now = 0L
        val log = MediaTimingLog()
        MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoMediaTrace, demandedAtMs = 0L).apply {
            now = 40L
            fallbackShown(DataSource.NETWORK)
            now = 90L
            fallbackShown(DataSource.MEMORY_CACHE)
            finish()
        }

        val event = log.snapshot().single().event
        assertEquals(MediaStartPath.NETWORK, event.path)
        assertEquals(40L, event.loadedMs)
    }

    private companion object {
        const val BLUE_MS = 150
        const val FRAME_MS = 100
    }
}

internal object NoMediaTrace : MediaTraceWriter {
    override fun begin(name: String, cookie: Int) = Unit
    override fun end(name: String, cookie: Int) = Unit
    override fun endAbandoned(name: String, cookie: Int) = Unit
    override fun endUnmeasured(name: String, cookie: Int) = Unit
}
