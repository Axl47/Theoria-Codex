package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifCurrentPageTest {
    @get:Rule val compose = createComposeRule()

    private val players = ObservedGifPlayers()
    private val requests = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
    private val incomingReleased = CountDownLatch(1)
    private val firstFrame = gif(frames = 1, trailer = false) + byteArrayOf(0x21, 0xFE.toByte())
    private val bytes = gif(frames = 2, trailer = true).let { whole ->
        val padding = ByteArray(PADDING_BLOCKS * COMMENT_BLOCK.size) { COMMENT_BLOCK[it % COMMENT_BLOCK.size] }
        firstFrame + padding + byteArrayOf(0) + whole.copyOfRange(firstFrame.size - 2, whole.size)
    }
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            requests += exchange.requestURI.path to exchange.requestHeaders.getFirst("Range")
            serve(exchange)
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    @After
    fun stop() {
        incomingReleased.countDown()
        server.stopAndAwaitHandlers()
        players.dispose()
    }

    @Test
    fun `only the current GIF page adds range requests to its download, not one swiping into view (ADR 0226, 0233)`() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Column {
                ViewerGifPlayer(SourceKey.PIXIV, listOf(url(CURRENT)), Modifier.size(100.dp), controls = controls(isActive = true), events = EVENTS)
                ViewerGifPlayer(SourceKey.PIXIV, listOf(url(INCOMING)), Modifier.size(100.dp), controls = controls(isActive = false), events = EVENTS)
            }
        }
        stepUntil("the current page never added a range beside the open incoming download") {
            players.size == 2 && ranges(CURRENT).any { it != null }
        }
        assertEquals(listOf<String?>(null), ranges(INCOMING))

        incomingReleased.countDown()
        stepUntil("both downloads never finished") { players.alive().count { it.downloaded() } == 2 }

        assertEquals(1, ranges(CURRENT).count { it == null })
        assertEquals("the incoming download finished with one request", listOf<String?>(null), ranges(INCOMING))
    }

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
            Thread.sleep(2L)
        }
    }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    private fun ranges(path: String): List<String?> = synchronized(requests) { requests.filter { it.first == path }.map { it.second } }

    private fun StreamedViewerGif.downloaded(): Boolean {
        val view = StreamedViewerGif::class.java.getDeclaredField("currentView").apply { isAccessible = true }.get(this) as Function0<*>
        val latest = checkNotNull(view.invoke())
        return latest.javaClass.getMethod("getOutcome").apply { isAccessible = true }.invoke(latest)?.toString() == "Complete"
    }

    private fun serve(exchange: HttpExchange) = exchange.use {
        val range = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.split('-')?.map(String::toInt)
        exchange.responseHeaders.add("Content-Type", "image/gif")
        exchange.responseHeaders.add("Accept-Ranges", "bytes")
        exchange.responseHeaders.add("ETag", "\"fixture\"")
        try {
            if (range != null) {
                val (start, end) = range
                exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${bytes.size}")
                exchange.sendResponseHeaders(206, (end - start + 1).toLong())
                exchange.responseBody.write(bytes, start, end - start + 1)
            } else if (exchange.requestURI.path == INCOMING) {
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(firstFrame)
                val sent = firstFrame.size + exchange.responseBody.holdUntil(filler = COMMENT_BLOCK) { incomingReleased.count == 0L }.toInt()
                exchange.responseBody.write(bytes, sent, bytes.size - sent)
            } else {
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        } catch (_: IOException) {
        }
    }

    private fun gif(frames: Int, trailer: Boolean) = FixtureGif(
        SIDE, SIDE,
        List(frames) { index -> FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() }, delayCentiseconds = 10) },
        globalPalette = intArrayOf(0xFF0000, 0x00FF00), trailer = trailer,
    ).encode()

    private fun controls(isActive: Boolean) = ViewerRendererControls(
        isActive = isActive, isPlaying = true, showControls = false, loopPlayback = true,
        playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
    )

    private companion object {
        const val SIDE = 8
        const val PADDING_BLOCKS = 16 * 1024
        const val CURRENT = "/current.gif"
        const val INCOMING = "/incoming.gif"
        const val WAIT_MS = 20_000L
        val COMMENT_BLOCK = ByteArray(256) { if (it == 0) 255.toByte() else 0 }
        val EVENTS = ViewerRendererEvents.feedCard(onDurationKnown = {})
    }
}
