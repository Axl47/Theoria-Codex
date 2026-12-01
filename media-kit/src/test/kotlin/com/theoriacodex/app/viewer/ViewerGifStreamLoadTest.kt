package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.domain.model.SourceKey
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
    fun `a neighbour indexes frame 1 from its partial file, is promoted when it becomes the page, and leaving it cancels the download (ADR 0235)`() = runBlocking(Dispatchers.IO) {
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
        val current = MutableStateFlow(false)
        val url = "http://127.0.0.1:${server.address.port}/neighbour.gif"
        var shown: StreamedViewerGif? = null

        withTimeout(TIMEOUT_MS) {
            val load = scope.launch { loadStreamedViewerGif(RuntimeEnvironment.getApplication(), url, SourceKey.PIXIV, current, start) { gif -> if (gif != null) shown = gif } }
            until { (shown?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            assertFalse(checkNotNull(shown?.timeline?.value).complete)
            current.value = true
            until { start.promoted == true }
            load.cancelAndJoin()
            until { disconnected.get() }
        }
        start.finish()

        val event = log.snapshot().single().event
        assertEquals(MediaStartPath.NETWORK, event.path)
        assertEquals(true, event.promoted)
        assertEquals(null, event.loadedMs)
        assertEquals(1, requests.get())
    }

    @Test
    fun `a GIF already on disk opens from the cache and sends no second request (ADR 0235)`() = runBlocking(Dispatchers.IO) {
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
        withTimeout(TIMEOUT_MS) { playUntilLoaded(context, url, current, warm) }
        assertTrue(openViewerGifStream(context, SourceKey.PIXIV, url, AdmissionRole.ACTIVE) { it.complete })
        val log = MediaTimingLog()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = log, trace = SilentTrace)

        val shown = withTimeout(TIMEOUT_MS) { playUntilLoaded(context, url, current, start) }
        start.finish()

        assertNotNull(shown.timeline.value)

        val event = log.snapshot().single().event
        assertEquals(MediaStartPath.CACHE, event.path)
        assertEquals(null, event.firstByteMs)
        assertEquals(1, requests.get())
    }

    @Test
    fun `a candidate that shows its player and times its first bytes but yields no GIF drops its player as it fails and leaves no timing on the finished copy that follows (ADR 0227, 0235)`() = runBlocking(Dispatchers.IO) {
        val log = MediaTimingLog()
        val clock = AtomicLong(0L)
        fun start() = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = clock::get, log = log, trace = SilentTrace)
        val retried = start()
        val rejectedShown = AtomicBoolean(false)
        val rejectedTimed = AtomicBoolean(false)
        val rejectedPlayers = CopyOnWriteArrayList<StreamedViewerGif?>()
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, GIF.size.toLong())
            exchange.responseBody.use { body ->
                if (exchange.requestURI.path == "/rejected.gif") {
                    body.write(REJECTED, 0, FRAME_END + SENT_PAST_FRAME)
                    body.flush()
                    val deadline = System.currentTimeMillis() + TIMEOUT_MS
                    while ((!rejectedShown.get() || !retried.hasFirstByte) && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
                    rejectedTimed.set(rejectedShown.get() && retried.hasFirstByte)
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
        val cold = start()
        withTimeout(TIMEOUT_MS) { playUntilLoaded(context, "$base/finished.gif", current, cold) }
        cold.finish()
        withTimeout(TIMEOUT_MS) {
            val rejected = loadStreamedGif(context, "$base/rejected.gif", SourceKey.PIXIV, current, retried, { gif ->
                rejectedPlayers += gif
                if (gif != null) rejectedShown.set(true)
            }) { bytes -> bytes.takeIf { it.contentEquals(GIF) } }
            assertEquals(null, rejected)
            assertEquals(null, rejectedPlayers.last())
            clock.set(ACCEPTED_AT_MS)
            playUntilLoaded(context, "$base/finished.gif", current, retried)
        }
        retried.finish()

        assertTrue(rejectedTimed.get())
        val (first, second) = log.snapshot().map { it.event }
        assertEquals(MediaStartPath.NETWORK, first.path)
        assertTrue(requireNotNull(first.firstByteMs) >= 0)
        assertEquals(MediaStartPath.CACHE, second.path)
        assertEquals(null, second.firstByteMs)
        assertEquals(ACCEPTED_AT_MS, second.loadedMs)
    }

    @Test
    fun `a page left while its player, stopped by a decode failure, waits for the complete file drops that player (ADR 0238)`() = runBlocking(Dispatchers.IO) {
        val release = CountDownLatch(1)
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, REJECTED.size.toLong())
            exchange.responseBody.use { body ->
                body.write(REJECTED, 0, FRAME_END + SENT_PAST_FRAME)
                body.flush()
                release.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                runCatching { body.write(REJECTED, FRAME_END + SENT_PAST_FRAME, REJECTED.size - FRAME_END - SENT_PAST_FRAME) }
            }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = MediaTimingLog(), trace = SilentTrace)
        val players = CopyOnWriteArrayList<StreamedViewerGif?>()
        val url = "http://127.0.0.1:${server.address.port}/left.gif"
        val load = scope.launch { loadStreamedGif(RuntimeEnvironment.getApplication(), url, SourceKey.PIXIV, MutableStateFlow(true), start, players::add) { it } }

        withTimeout(TIMEOUT_MS) { until { players.lastOrNull()?.timeline?.value?.stopped == true } }
        load.cancelAndJoin()
        release.countDown()

        assertNull(players.last())
    }

    @Test
    fun `a first frame the streaming decoder cannot decode drops its player, records a rejection before frame 1 and falls back to the complete file (ADR 0238)`() = runBlocking(Dispatchers.IO) {
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, UNDECODABLE.size.toLong())
            exchange.responseBody.use { it.write(UNDECODABLE) }
        }
        server.start()
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = MediaTimingLog(), trace = SilentTrace)
        val players = CopyOnWriteArrayList<StreamedViewerGif?>()
        val url = "http://127.0.0.1:${server.address.port}/undecodable.gif"
        val load = scope.async { loadStreamedGif(RuntimeEnvironment.getApplication(), url, SourceKey.PIXIV, MutableStateFlow(true), start, players::add) { it } }

        withTimeout(TIMEOUT_MS) { until { players.lastOrNull() != null } }
        assertNull(checkNotNull(players.last()).decodeFrame(0))
        val decoded = withTimeout(TIMEOUT_MS) { load.await() }

        assertEquals(UNDECODABLE.size, checkNotNull(decoded).value.size)
        assertNull(players.last())
        assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
    }

    @Test
    fun `a candidate whose file was ready before both decoders rejected it leaves no ready time for the candidate that follows (ADR 0227, 0238)`() = runBlocking(Dispatchers.IO) {
        server.createContext("/") { exchange ->
            val bytes = if (exchange.requestURI.path == "/undecodable.gif") UNDECODABLE else GIF
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        val context = RuntimeEnvironment.getApplication()
        val current = MutableStateFlow(true)
        val log = MediaTimingLog()
        val clock = AtomicLong(0L)
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = clock::get, log = log, trace = SilentTrace)
        val players = CopyOnWriteArrayList<StreamedViewerGif?>()
        val load = scope.async { loadStreamedGif(context, "$base/undecodable.gif", SourceKey.PIXIV, current, start, players::add) { null } }

        withTimeout(TIMEOUT_MS) { until { start.hasLoaded } }
        assertNull(checkNotNull(players.last()).decodeFrame(0))
        assertNull(withTimeout(TIMEOUT_MS) { load.await() })
        assertFalse(start.hasLoaded)
        clock.set(ACCEPTED_AT_MS)
        withTimeout(TIMEOUT_MS) { playUntilLoaded(context, "$base/finished.gif", current, start) }
        start.finish()

        assertEquals(ACCEPTED_AT_MS, log.snapshot().single().event.loadedMs)
    }

    @Test
    fun `a player stopped by a later block stays shown while the download continues, and is dropped as a rejection before frame 1 once frame 1 fails to decode (ADR 0238)`() = runBlocking(Dispatchers.IO) {
        val stages = serveInStages(UNDRAWN)
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = MediaTimingLog(), trace = SilentTrace)
        val players = CopyOnWriteArrayList<StreamedViewerGif?>()
        val url = "http://127.0.0.1:${server.address.port}/late.gif"
        val display = ViewerGifDisplay(start)
        val load = scope.async { loadStreamedGif(RuntimeEnvironment.getApplication(), url, SourceKey.PIXIV, MutableStateFlow(true), start, players::add, display) { it } }

        val stopped = withTimeout(TIMEOUT_MS) { stoppedPlayer(players, stages) }
        assertSame(stopped, players.last())
        assertNull(start.streamRejection)
        assertNull(stopped.decodeFrame(0))
        withTimeout(TIMEOUT_MS) { until { players.last() == null } }
        assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
        assertFalse(load.isCompleted)
        display.streamedWriter(stopped.source).publish(ImageBitmap(1, 1), 0, partial = false)
        assertNull(display.frameFor(stopped.source))
        assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
        stages.rest.countDown()

        assertEquals(UNDRAWN.size, checkNotNull(withTimeout(TIMEOUT_MS) { load.await() }).value.size)
    }

    @Test
    fun `a stopped player that never drew stays shown until the complete file is ready, then is dropped as a rejection before frame 1 (ADR 0238)`() = runBlocking(Dispatchers.IO) {
        val stages = serveInStages(UNDRAWN)
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = MediaTimingLog(), trace = SilentTrace)
        val players = CopyOnWriteArrayList<StreamedViewerGif?>()
        val url = "http://127.0.0.1:${server.address.port}/undrawn.gif"
        val load = scope.async { loadStreamedGif(RuntimeEnvironment.getApplication(), url, SourceKey.PIXIV, MutableStateFlow(true), start, players::add) { it } }

        val stopped = withTimeout(TIMEOUT_MS) { stoppedPlayer(players, stages) }
        assertSame(stopped, players.last())
        assertNull(start.streamRejection)
        assertFalse(load.isCompleted)
        stages.rest.countDown()
        val decoded = withTimeout(TIMEOUT_MS) { load.await() }

        assertEquals(UNDRAWN.size, checkNotNull(decoded).value.size)
        assertFalse(stopped.canShowFrame)
        assertNull(players.last())
        assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
    }

    private class Stages {
        val more = CountDownLatch(1)
        val rest = CountDownLatch(1)
    }

    private fun serveInStages(bytes: ByteArray): Stages {
        val stages = Stages()
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", "image/gif")
            exchange.sendResponseHeaders(HTTP_OK, bytes.size.toLong())
            exchange.responseBody.use { body ->
                body.write(bytes, 0, FRAME_END)
                body.flush()
                stages.more.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                body.write(bytes, FRAME_END, SENT_PAST_FRAME)
                body.flush()
                stages.rest.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                runCatching { body.write(bytes, FRAME_END + SENT_PAST_FRAME, bytes.size - FRAME_END - SENT_PAST_FRAME) }
            }
        }
        server.executor = Executors.newCachedThreadPool()
        server.start()
        return stages
    }

    private suspend fun stoppedPlayer(players: List<StreamedViewerGif?>, stages: Stages): StreamedViewerGif {
        until { players.lastOrNull()?.timeline?.value != null }
        val shown = checkNotNull(players.last())
        assertFalse(checkNotNull(shown.timeline.value).stopped)
        stages.more.countDown()
        until { shown.timeline.value?.stopped == true }
        return shown
    }

    private suspend fun playUntilLoaded(context: Application, url: String, current: MutableStateFlow<Boolean>, start: MediaStart): StreamedViewerGif {
        var shown: StreamedViewerGif? = null
        val load = scope.launch { loadStreamedViewerGif(context, url, SourceKey.PIXIV, current, start) { gif -> if (gif != null) shown = gif } }
        until { start.hasLoaded && shown != null }
        load.cancelAndJoin()
        return checkNotNull(shown)
    }

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val ACCEPTED_AT_MS = 1_000L
        const val HTTP_OK = 200
        const val SENT_PAST_FRAME = 4_096
        const val TRICKLE_MS = 20L
        const val POLL_MS = 5L
        const val TIMEOUT_MS = 15_000L
        const val PADDING = 256 * 1024
        const val UNKNOWN_BLOCK: Byte = 0x55
        const val FIRST_LZW_BYTE_FROM_END = 4
        const val LZW_CODE_PAST_CLEAR: Byte = 0x07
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
        val UNDECODABLE: ByteArray = GIF.copyOf().also { it[FRAME_END - FIRST_LZW_BYTE_FROM_END] = LZW_CODE_PAST_CLEAR }
        val UNDRAWN: ByteArray = UNDECODABLE.copyOf().also { it[FRAME_END] = UNKNOWN_BLOCK }
    }
}
