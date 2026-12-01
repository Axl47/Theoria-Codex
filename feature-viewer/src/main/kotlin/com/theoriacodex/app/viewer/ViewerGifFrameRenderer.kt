@file:Suppress("DEPRECATION")

package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Movie
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.theoriacodex.app.diagnostics.MediaStart
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class ViewerGifFrameRenderer(
    private val width: Int,
    private val height: Int,
    private val start: MediaStart? = null,
    private val frameAt: (positionMs: Int) -> Int = { it },
    private val partial: () -> Boolean = { false },
    private val drawFrame: (Bitmap, frame: Int) -> Boolean?,
) {
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set

    private val requested = AtomicInteger(-1)
    private val scheduled = AtomicBoolean(false)
    private val renderTask = Runnable(::renderLatest)
    @Volatile private var closed = false
    private var shown: Bitmap? = null
    private var spare: Bitmap? = null
    private var renderedFrame = -1
    private var buffersCreated = 0
    private var firstShown = false
    private var moved = false

    fun request(positionMs: Int) {
        requested.set(positionMs.coerceAtLeast(0))
        schedule()
    }

    fun refresh() = schedule()

    fun close(): ImageBitmap? {
        val last = frame
        closed = true
        shown = null
        frame = null
        gifRenderThread.execute { spare = null }
        return last
    }

    private fun schedule() {
        if (scheduled.compareAndSet(false, true)) gifRenderThread.execute(renderTask)
    }

    private fun renderLatest() {
        scheduled.set(false)
        if (closed) return
        val position = requested.get()
        if (position < 0) return
        val frame = frameAt(position)
        if (frame == renderedFrame) return
        val target = spare ?: newBuffer() ?: return
        spare = null
        val changed = traceMediaSection(MediaTraceSections.VIEWER_GIF_RENDER) { drawFrame(target, frame) }
        if (changed == null) {
            spare = target
            return
        }
        renderedFrame = frame
        mainHandler.post { publish(target, changed) }
    }

    private fun newBuffer(): Bitmap? {
        if (buffersCreated >= GIF_RENDER_BUFFERS) return null
        buffersCreated += 1
        return Bitmap.createBitmap(width.coerceAtLeast(1), height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    }

    private fun publish(bitmap: Bitmap, changed: Boolean) {
        if (closed) return
        val previous = shown
        shown = bitmap
        frame = bitmap.asImageBitmap()
        if (!moved) noteStart(changed)
        gifRenderThread.execute { if (previous != null) spare = previous; schedule() }
    }

    private fun noteStart(changed: Boolean) {
        val start = start ?: return
        when {
            !firstShown -> { firstShown = true; start.firstFrame(fromPrefix = partial()) }
            changed -> { moved = true; start.firstMotion() }
        }
    }

    companion object {
        fun of(movie: Movie, start: MediaStart? = null) =
            ViewerGifFrameRenderer(movie.width(), movie.height(), start) { bitmap, positionMs ->
                bitmap.eraseColor(0)
                movie.setTime(positionMs).also { movie.draw(Canvas(bitmap), 0f, 0f) }
            }

        fun of(gif: StreamedViewerGif, width: Int, height: Int, start: MediaStart? = null) =
            ViewerGifFrameRenderer(width, height, start, { gif.frameAt(it.toLong()) }, { gif.partial }, drawnFrameChanges(gif::draw))

        private const val GIF_RENDER_BUFFERS = 2
        private val mainHandler = Handler(Looper.getMainLooper())
        private val gifRenderThread: Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ViewerGifRender").apply { isDaemon = true }
        }
    }
}

internal fun drawnFrameChanges(draw: (Bitmap, Int) -> Int?): (Bitmap, Int) -> Boolean? {
    var drawn: Int? = null
    return { bitmap, frame -> draw(bitmap, frame)?.let { shown -> (shown != drawn).also { drawn = shown } } }
}

internal class ViewerGifHandOff(private val movieShown: () -> Boolean) {
    var held by mutableStateOf<ImageBitmap?>(null)
        private set

    fun close(renderer: ViewerGifFrameRenderer) {
        held = renderer.close().takeIf { movieShown() }
    }

    fun frame(movie: ViewerGifFrameRenderer): ImageBitmap? = movie.frame ?: held

    fun release() {
        held = null
    }
}
