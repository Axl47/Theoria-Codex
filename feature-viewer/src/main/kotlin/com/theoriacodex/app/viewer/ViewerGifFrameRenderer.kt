@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.util.WeakHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class ViewerGifFrameRenderer(
    private val width: Int,
    private val height: Int,
    private val writer: ViewerGifWriter? = null,
    frameAt: (positionMs: Long) -> Int = { it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() },
    partial: () -> Boolean = { false },
    drawFrame: (Bitmap, frame: Int) -> Int?,
) {
    private class Decoder(val frameAt: (Long) -> Int, val partial: () -> Boolean, val draw: (Bitmap, Int) -> Int?)

    private var decoder: Decoder? = Decoder(frameAt, partial, drawFrame)
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set
    val painted by derivedStateOf { frame != null }
    var drawnFrame by mutableIntStateOf(-1)
        private set
    var drawnRequest by mutableIntStateOf(-1)
        private set

    private val requested = AtomicLong(-1L)
    private val scheduled = AtomicBoolean(false)
    private val renderTask = Runnable(::renderLatest)
    @Volatile private var closed = false
    private var shown: Bitmap? = null
    private var spare: Bitmap? = null
    private var renderedFrame = -1
    private var buffersCreated = 0

    fun request(positionMs: Long) {
        requested.set(positionMs.coerceAtLeast(0L))
        schedule()
    }

    fun refresh() = schedule()

    fun close() {
        closed = true
        shown = null
        frame = null
        gifRenderThread.execute {
            spare = null
            decoder = null
        }
    }

    private fun schedule() {
        if (scheduled.compareAndSet(false, true)) gifRenderThread.execute(renderTask)
    }

    private fun renderLatest() {
        scheduled.set(false)
        val source = decoder.takeUnless { closed } ?: return
        val position = requested.get()
        if (position < 0L) return
        val frame = source.frameAt(position)
        if (frame == renderedFrame) return
        val target = spare ?: newBuffer() ?: return
        spare = null
        val drawn = traceMediaSection(MediaTraceSections.VIEWER_GIF_RENDER) { source.draw(target, frame) }
        if (drawn == null) {
            spare = target
            return
        }
        renderedFrame = frame
        mainHandler.post { publish(target, drawn, frame) }
    }

    private fun newBuffer(): Bitmap? {
        if (buffersCreated >= GIF_RENDER_BUFFERS) return null
        buffersCreated += 1
        return Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    }

    private fun publish(bitmap: Bitmap, drawn: Int, asked: Int) {
        if (closed) return
        val previous = shown
        shown = bitmap
        val image = bitmap.asImageBitmap()
        frame = image
        drawnFrame = drawn
        drawnRequest = asked
        writer?.publish(drawn, decoder?.partial?.invoke() == true)
        gifRenderThread.execute { if (previous != null) spare = previous; schedule() }
    }

    companion object {
        fun of(movie: Movie, writer: ViewerGifWriter? = null) =
            ViewerGifFrameRenderer(movie.width(), movie.height(), writer, drawFrame = movieFrames(movie))

        fun of(gif: StreamedViewerGif, width: Int, height: Int, writer: ViewerGifWriter? = null) =
            ViewerGifFrameRenderer(width, height, writer, gif::frameAt, { gif.partial }, gif::draw)

        private const val GIF_RENDER_BUFFERS = 2
        private val mainHandler = Handler(Looper.getMainLooper())
        private val gifRenderThread: Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ViewerGifRender").apply { isDaemon = true }
        }
    }
}

private val timeSetBy = WeakHashMap<Any, Any>()

private fun movieFrames(movie: Movie) = sharedClockFrames(movie, movie::setTime) { movie.draw(it, 0f, 0f) }

internal fun sharedClockFrames(clock: Any, setTime: (Int) -> Boolean, draw: (Canvas) -> Unit): (Bitmap, Int) -> Int {
    val owner = Any()
    var shown = 0
    var shownAtMs: Int? = null
    return { bitmap, positionMs ->
        bitmap.eraseColor(0)
        if (timeSetBy.put(clock, owner) !== owner) shownAtMs?.let(setTime)
        if (setTime(positionMs)) shown += 1
        shownAtMs = positionMs
        draw(Canvas(bitmap))
        shown
    }
}
