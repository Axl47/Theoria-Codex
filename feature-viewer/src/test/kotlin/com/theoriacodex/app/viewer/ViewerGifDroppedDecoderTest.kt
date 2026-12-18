package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.domain.model.SourceKey
import java.net.InetSocketAddress
import java.lang.ref.WeakReference
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [RefusingMovie::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifDroppedDecoderTest {
    @get:Rule val compose = createComposeRule()

    private val downloads = CopyOnWriteArrayList<ByteArray>()
    private val requests = AtomicInteger()
    private val serving = ConcurrentHashMap.newKeySet<Int>()
    private val holding = ConcurrentHashMap.newKeySet<Int>()
    private val cut = CountDownLatch(1)
    private val finish = CountDownLatch(1)
    private val cutResume = CountDownLatch(1)
    private val ownDownloads = ConcurrentHashMap<String, ByteArray>()
    @Volatile private var validator: String? = null
    private val closeAll = CountDownLatch(1)
    private val renderGate = CountDownLatch(1)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.use {
                val index = requests.getAndIncrement()
                val download = ownDownloads[exchange.requestURI.path] ?: downloads.getOrNull(index)
                if (download == null) {
                    if (validator != null && index > REFUSED_REQUEST) {
                        exchange.sendResponseHeaders(200, 0)
                        exchange.responseBody.holdBeforeFirstFrame(solidGif()) { holding += index; closeAll.count == 0L }
                    } else {
                        exchange.sendResponseHeaders(404, -1)
                    }
                    return@use
                }
                exchange.responseHeaders.add("Content-Type", "image/gif")
                validator?.let { exchange.responseHeaders.add("ETag", it) }
                exchange.sendResponseHeaders(200, download.size + UNSENT_BYTES)
                serving += index
                try {
                    exchange.responseBody.write(download)
                    val sent = exchange.responseBody.holdUntil(filler = byteArrayOf(1, 0)) {
                        holding += index
                        closeAll.count == 0L || index == 0 && (cut.count == 0L || finish.count == 0L) ||
                            index == RESUME_REQUEST && cutResume.count == 0L
                    }
                    if (index == 0 && finish.count == 0L) {
                        exchange.responseBody.write(ByteArray((UNSENT_BYTES - sent).toInt()))
                        exchange.responseBody.flush()
                    }
                } finally {
                    serving -= index
                }
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    private val players = ObservedGifPlayers()
    private var mounted by mutableStateOf(true)
    private var locations by mutableStateOf(emptyList<String>())
    private var playing by mutableStateOf(true)

    @Before
    fun refuseEveryMovie() = RefusingMovie.reset()

    @After
    fun stop() {
        renderGate.countDown()
        closeAll.countDown()
        server.stopAndAwaitHandlers()
        players.dispose()
    }

    @Test
    fun `a player rejected before its first frame frees its decoder at once and is unreachable once that download completes (ADR 0238)`() {
        downloads += damagedGif(frame = 0)
        holdRenderThread()
        open()
        awaitFirstPlayer(drawsFrame = false)
        val decoder = decoderOfFirstPlayer()

        renderGate.countDown()
        awaitRejection()
        assertFalse("a frame was drawn", centre() in FRAME_COLOURS)
        assertDecoderFreedWhileDownloading(decoder)
        assertEquals(emptyList<String>(), loadEndings(attempt = 1))
        finish.countDown()
        awaitFirstLoadEnding("Movie decoder rejected the GIF")
        assertEquals("the stand-in Movie was not the decoder that refused the file", 1, RefusingMovie.offered.size)

        assertDroppedAndUnreachable()
    }

    @Test
    fun `a player rejected after it showed frames frees its decoder at once and is unreachable once its page is left (ADR 0238)`() {
        downloads += damagedGif(frame = 1)
        playing = false
        open()
        awaitFirstPlayer()
        assertEquals(RED, centre())
        val decoder = decoderOfFirstPlayer()

        playing = true
        awaitRejection()
        assertDecoderFreedWhileDownloading(decoder)
        mounted = false

        assertDroppedAndUnreachable()
    }

    @Test
    fun `a player replaced by another version is unreachable while the replacement downloads (ADR 0238)`() {
        downloads += solidGif()
        downloads += solidGif()
        open()
        awaitFirstPlayer()

        cut.countDown()
        stepUntil("the other version never showed a player of its own") { players.size == 2 }

        assertDroppedAndUnreachable()
        assertStillDownloading(requestCount = 2)
    }

    @Test
    fun `a player whose download failed before the whole GIF arrived is unreachable (ADR 0238)`() {
        validator = "\"one-version\""
        repeat(2) { downloads += unfinishedGif() }
        open()
        awaitFirstPlayer()

        cut.countDown()
        stepUntil("the interrupted download was never resumed and held") { RESUME_REQUEST in holding }
        assertFirstPlayerStillShown()
        assertEquals(emptyList<String>(), loadEndings(attempt = 1))
        cutResume.countDown()
        awaitFirstLoadEnding("Http")

        assertDroppedAndUnreachable()
        stepUntil("the next attempt was never held") { NEXT_ATTEMPT_REQUEST in holding }
        assertNull(players.first())
        assertEquals("the next attempt must not have ended", emptyList<String>(), loadEndings(attempt = 2))
        assertEquals("no other version may have taken the player's place", 1, players.size)
    }

    @Test
    fun `a player whose page left composition is unreachable while it was still downloading (ADR 0238)`() {
        downloads += solidGif()
        open()
        awaitFirstPlayer()

        mounted = false

        assertDroppedAndUnreachable()
    }

    @Test
    fun `a player whose page state was rebuilt for new locations is unreachable while it was still downloading (ADR 0238)`() {
        downloads += solidGif()
        open()
        awaitFirstPlayer()
        val next = url()
        ownDownloads[URI(next).path] = yellowGif()
        assertTrue("the first download must still be open at the switch", 0 in serving)

        locations = listOf(next)
        stepUntil("the new locations never painted their own GIF") { centre() == YELLOW }

        assertDroppedAndUnreachable()
    }

    @Test
    fun `a renderer closed while a draw is running keeps its decoder until that draw ends, then drops it (ADR 0238)`() {
        val drawing = CountDownLatch(1)
        val renderer = ViewerGifFrameRenderer(SIDE, SIDE) { _, frame ->
            drawing.countDown()
            renderGate.await()
            frame
        }
        renderer.request(0L)
        assertTrue("the draw never started", drawing.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))

        renderer.close()
        assertNotNull(decoderOf(renderer))

        renderGate.countDown()
        val drained = CountDownLatch(1)
        viewerGifRenderThread().execute { drained.countDown() }
        assertTrue(drained.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        assertNull(decoderOf(renderer))
    }

    private fun open() {
        locations = listOf(url())
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val controls = ViewerRendererControls(
                isActive = true, isPlaying = playing, showControls = false, loopPlayback = true,
                playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
            )
            Box(Modifier.size(40.dp).testTag("gif")) {
                if (mounted) ViewerGifPlayer(
                    SourceKey.PIXIV, locations, Modifier.size(40.dp), controls = controls,
                    events = ViewerRendererEvents.feedCard(onDurationKnown = {}),
                )
            }
        }
    }

    private fun url() = "http://127.0.0.1:${server.address.port}/${UUID.randomUUID()}.gif"

    private fun awaitFirstPlayer(drawsFrame: Boolean = true) {
        stepUntil("no streamed player was shown") { players.size > 0 }
        repeat(SETTLE_STEPS) { step() }
        if (drawsFrame) {
            stepUntil("no frame was drawn before the player was dropped") { centre() in FRAME_COLOURS }
        } else {
            assertFalse("a frame was drawn", centre() in FRAME_COLOURS)
        }
        assertFirstPlayerAliveAndDownloading()
    }

    private fun assertFirstPlayerAliveAndDownloading() {
        val player = checkNotNull(players.first()) { "the first player must be alive before it is dropped" }
        assertFalse("the first player's download must still be open", player.timeline.value?.settled == true)
        assertTrue(0 in serving)
    }

    private fun awaitRejection() = stepUntil("the page never dropped the player") {
        players.pageLoad() == ViewerGifLoad.Loading
    }

    private fun decoderOfFirstPlayer(): WeakReference<Any> {
        val raster = checkNotNull(rasterOf(checkNotNull(players.first())))
        return WeakReference(checkNotNull(raster.javaClass.getDeclaredField("decoder").apply { isAccessible = true }.get(raster)))
    }

    private fun rasterOf(player: StreamedViewerGif): Any? =
        StreamedViewerGif::class.java.getDeclaredField("raster").apply { isAccessible = true }.get(player)

    private fun assertDecoderFreedWhileDownloading(decoder: WeakReference<Any>) {
        stepUntil("the rejected decoder is still reachable while its download is open") {
            System.gc()
            decoder.get() == null
        }
        assertTrue(0 in serving)
    }

    private fun assertDroppedAndUnreachable() = stepUntil("the dropped player is still reachable") {
        System.gc()
        players.first() == null
    }

    private fun assertFirstPlayerStillShown() {
        repeat(SETTLE_STEPS) { step() }
        val player = checkNotNull(players.first()) { "the resumed download's player is gone" }
        assertSame("the resumed download must belong to the player on screen", player, (players.pageLoad() as? ViewerGifLoad.Streaming)?.gif)
    }

    private fun loadEndings(attempt: Int) = ShadowLog.getLogs().map { it.msg }
        .filter { it.startsWith("GIF movie load failed") && "attempt=$attempt " in it && " at http://127.0.0.1:${server.address.port}: " in it }

    private fun awaitFirstLoadEnding(reason: String) =
        stepUntil("the first load never ended with: $reason") { loadEndings(attempt = 1).any { it.endsWith(": $reason") } }

    private fun assertStillDownloading(requestCount: Int) {
        assertEquals(requestCount, requests.get())
        assertTrue("download $requestCount must still be open", requestCount - 1 in serving)
    }

    private fun centre(): Int = compose.onNodeWithTag("gif").captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2].toArgb() }

    private fun holdRenderThread() = viewerGifRenderThread().execute { renderGate.await() }

    private fun decoderOf(renderer: ViewerGifFrameRenderer): Any? =
        ViewerGifFrameRenderer::class.java.getDeclaredField("decoder").apply { isAccessible = true }.get(renderer)

    private fun step() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        Thread.sleep(2L)
    }

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            step()
        }
    }

    private fun frames(count: Int) = List(count) { index ->
        FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() }, delayCentiseconds = DELAY_CS)
    }

    private fun gifOf(count: Int, trailer: Boolean = true) =
        FixtureGif(SIDE, SIDE, frames(count), globalPalette = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF), trailer = trailer).encode()

    private fun solidGif() = gifOf(3)

    private fun yellowGif() = FixtureGif(
        SIDE, SIDE, listOf(FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE), delayCentiseconds = DELAY_CS)),
        globalPalette = IntArray(3) { YELLOW and RGB_MASK },
    ).encode()

    private fun unfinishedGif() = gifOf(2, trailer = false) + byteArrayOf(EXTENSION, COMMENT)

    private fun damagedGif(frame: Int) = gifOf(3).also { bytes ->
        val lzwStart = gifOf(frame, trailer = false).size + FRAME_HEADER_BYTES
        bytes[lzwStart] = ALL_BITS
        bytes[lzwStart + 1] = ALL_BITS
    }

    private companion object {
        const val SIDE = 8
        const val RED = 0xFFFF0000.toInt()
        val FRAME_COLOURS = setOf(RED, 0xFF00FF00.toInt(), 0xFF0000FF.toInt())
        const val YELLOW = 0xFFFFFF00.toInt()
        const val RGB_MASK = 0xFFFFFF
        const val DELAY_CS = 10
        const val FRAME_HEADER_BYTES = 20
        const val ALL_BITS: Byte = -1
        const val EXTENSION: Byte = 0x21
        const val COMMENT: Byte = -2
        const val UNSENT_BYTES = 10_000L
        const val RESUME_REQUEST = 1
        const val REFUSED_REQUEST = 2
        const val NEXT_ATTEMPT_REQUEST = 3
        const val SETTLE_STEPS = 20
        const val TIMEOUT_MS = 20_000L
    }
}
