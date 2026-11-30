package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifPosterTest {
    @Test
    fun `a restart that brings the same frame 1 keeps the painted frame, a different one repaints, and frame 1 is timed once from the prefix (ADR 0227, 0235)`() = runBlocking {
        var now = 0L
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = SilentTrace, demandedAtMs = 0L)
        val rendered = mutableListOf<ImageBitmap>()
        val poster = ViewerGifPoster(start, render = { ImageBitmap(2, 2).also(rendered::add) }, publish = { it() })

        now = 40L
        poster.offer(byteArrayOf(1, 2, 3))
        val first = poster.frame
        now = 90L
        poster.offer(byteArrayOf(1, 2, 3))
        assertSame(first, poster.frame)
        poster.offer(byteArrayOf(1, 2, 4))
        start.finish()

        assertEquals(2, rendered.size)
        assertSame(rendered.last(), poster.frame)
        val event = log.snapshot().single().event
        assertEquals(40L, event.firstFrameMs)
        assertEquals(true, event.prefixFrame)
        assertNull(event.firstMotionMs)
    }
}

internal object SilentTrace : MediaTraceWriter {
    override fun begin(name: String, cookie: Int) = Unit
    override fun end(name: String, cookie: Int) = Unit
    override fun endAbandoned(name: String, cookie: Int) = Unit
    override fun endUnmeasured(name: String, cookie: Int) = Unit
}
