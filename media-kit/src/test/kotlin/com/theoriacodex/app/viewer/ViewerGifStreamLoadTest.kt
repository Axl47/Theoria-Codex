package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.domain.model.SourceKey
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifStreamLoadTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    @After
    fun tearDown() {
        scope.cancel()
        server.stop(0)
    }

    @Test
    fun `a neighbour paints frame 1 from its partial file, is promoted when it becomes the page, and leaving it cancels the download (ADR 0235)`() = runBlocking(Dispatchers.IO) {
        val requests = AtomicInteger()
        val disconnected = AtomicBoolean(false)
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, GIF.size.toLong())
            try {
                exchange.responseBody.write(GIF, 0, FRAME_END + SENT_PAST_FRAME)
                exchange.responseBody.flush()
                var position = FRAME_END + SENT_PAST_FRAME
                while (position < GIF.size) {
                    Thread.sleep(TRICKLE_MS)
                    exchange.responseBody.write(GIF, position, 1)
                    exchange.responseBody.flush()
                    position += 1
                }
            } catch (_: IOException) {
                disconnected.set(true)
            } finally {
                exchange.close()
            }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = log, trace = SilentTrace)
        val poster = ViewerGifPoster(start, render = { ImageBitmap(1, 1) }, publish = { it() })
        val current = MutableStateFlow(false)
        val url = "http://127.0.0.1:${server.address.port}/neighbour.gif"

        withTimeout(TIMEOUT_MS) {
            val load = scope.launch { loadStreamedViewerGif(RuntimeEnvironment.getApplication(), url, SourceKey.PIXIV, current, poster) {} }
            until { poster.frame != null }
            current.value = true
            until { start.promoted == true }
            load.cancelAndJoin()
            until { disconnected.get() }
        }
        start.finish()

        val event = log.snapshot().single().event
        assertEquals(MediaStartPath.NETWORK, event.path)
        assertEquals(true, event.prefixFrame)
        assertEquals(true, event.promoted)
        assertEquals(null, event.loadedMs)
        assertEquals(1, requests.get())
    }

    @Test
    fun `a GIF already on disk opens without a frame-1 painter and sends no second request (ADR 0235)`() = runBlocking(Dispatchers.IO) {
        val requests = AtomicInteger()
        server.createContext("/") { exchange ->
            requests.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, GIF.size.toLong())
            exchange.responseBody.use { it.write(GIF) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/finished.gif"
        val context = RuntimeEnvironment.getApplication()
        val current = MutableStateFlow(true)
        val warm = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = MediaTimingLog(), trace = SilentTrace)
        withTimeout(TIMEOUT_MS) { playUntilLoaded(context, url, current, ViewerGifPoster(warm, render = { ImageBitmap(1, 1) }, publish = { it() })) }
        assertEquals(null, openViewerGifStream(context, SourceKey.PIXIV, url, AdmissionRole.ACTIVE) { it.posterSteps() })
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = log, trace = SilentTrace)
        val poster = ViewerGifPoster(start, render = { ImageBitmap(1, 1) }, publish = { it() })

        val shown = withTimeout(TIMEOUT_MS) { playUntilLoaded(context, url, current, poster) }
        start.finish()

        assertNotNull(shown.timeline.value)

        val event = log.snapshot().single().event
        assertEquals(MediaStartPath.CACHE, event.path)
        assertEquals(null, poster.frame)
        assertNotEquals(true, event.prefixFrame)
        assertEquals(1, requests.get())
    }

    @Test
    fun `a candidate that paints frame 1 and times its first bytes but yields no GIF clears its poster as it fails and leaves no timing on the finished copy that follows (ADR 0227, 0235)`() = runBlocking(Dispatchers.IO) {
        val log = MediaTimingLog()
        fun poster() = ViewerGifPoster(MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = log, trace = SilentTrace), render = { ImageBitmap(1, 1) }, publish = { it() })
        val retried = poster()
        val rejectedTimed = AtomicBoolean(false)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, GIF.size.toLong())
            exchange.responseBody.use { body ->
                if (exchange.requestURI.path == "/rejected.gif") {
                    body.write(REJECTED, 0, FRAME_END + SENT_PAST_FRAME)
                    body.flush()
                    val deadline = System.currentTimeMillis() + TIMEOUT_MS
                    while ((retried.frame == null || retried.start?.hasFirstByte != true) && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
                    rejectedTimed.set(retried.frame != null && retried.start?.hasFirstByte == true)
                    body.write(REJECTED, FRAME_END + SENT_PAST_FRAME, REJECTED.size - FRAME_END - SENT_PAST_FRAME)
                } else {
                    body.write(GIF)
                }
            }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        val context = RuntimeEnvironment.getApplication()
        val current = MutableStateFlow(true)
        val cold = poster()
        withTimeout(TIMEOUT_MS) { playUntilLoaded(context, "$base/finished.gif", current, cold) }
        checkNotNull(cold.start).finish()
        withTimeout(TIMEOUT_MS) {
            val rejected = loadStreamedGif(context, "$base/rejected.gif", SourceKey.PIXIV, current, retried, {}) { bytes -> bytes.takeIf { it.contentEquals(GIF) } }
            assertEquals(null, rejected)
            assertEquals(null, retried.frame)
            playUntilLoaded(context, "$base/finished.gif", current, retried)
        }
        checkNotNull(retried.start).finish()

        assertTrue(rejectedTimed.get())
        assertEquals(null, retried.frame)
        val (first, second) = log.snapshot().map { it.event }
        assertEquals(MediaStartPath.NETWORK, first.path)
        assertTrue(requireNotNull(first.firstByteMs) >= 0)
        assertEquals(MediaStartPath.CACHE, second.path)
        assertEquals(null, second.firstByteMs)
    }

    private suspend fun playUntilLoaded(context: Application, url: String, current: MutableStateFlow<Boolean>, poster: ViewerGifPoster): StreamedViewerGif {
        var shown: StreamedViewerGif? = null
        val load = scope.launch { loadStreamedViewerGif(context, url, SourceKey.PIXIV, current, poster) { gif -> if (gif != null) shown = gif } }
        until { checkNotNull(poster.start).hasLoaded && shown != null }
        load.cancelAndJoin()
        return checkNotNull(shown)
    }

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val HTTP_OK = 200
        const val SENT_PAST_FRAME = 4_096
        const val TRICKLE_MS = 20L
        const val POLL_MS = 5L
        const val TIMEOUT_MS = 15_000L
        const val PADDING = 256 * 1024
        const val UNKNOWN_BLOCK: Byte = 0x55
        val FRAME = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 3, 0, 2, 0, 0x80.toByte(), 0, 0,
            -1, 0, 0, 0, 0, -1,
            0x21, 0xF9.toByte(), 4, 0, 10, 0, 0, 0,
            0x2C, 0, 0, 0, 0, 3, 0, 2, 0, 0,
            2, 3, 68, 108, 5, 0,
        )
        val FRAME_END = FRAME.size
        val GIF: ByteArray = ByteArrayOutputStream().apply {
            write(FRAME)
            write(byteArrayOf(0x21, 0xFE.toByte()))
            repeat(PADDING / 255) {
                write(255)
                write(ByteArray(255))
            }
            write(0)
            write(0x3B)
        }.toByteArray()
        val REJECTED: ByteArray = GIF.copyOf().also { it[FRAME_END] = UNKNOWN_BLOCK }
    }
}
