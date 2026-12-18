package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.EventListener
import coil.ImageLoader
import coil.decode.ImageDecoderDecoder
import coil.request.ImageRequest
import com.sun.net.httpserver.HttpServer
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.domain.model.SourceKey
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, shadows = [RefusingMovie::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifFallbackStillTest {
    @get:Rule val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val requests = ConcurrentHashMap<String, AtomicInteger>()
    private val stills = AtomicInteger()
    private val completions = AtomicInteger()
    private val readies = AtomicInteger()
    private val loads = AtomicInteger()
    private var playing by mutableStateOf(true)
    private val poster by lazy {
        ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).apply { eraseColor(POSTER_COLOR) }.compress(Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
    }
    private val animated = FixtureGif(
        SIDE, SIDE,
        List(2) { index -> FixtureFrame(0, 0, SIDE, SIDE, ByteArray(SIDE * SIDE) { index.toByte() }, delayCentiseconds = 10) },
        globalPalette = intArrayOf(0x00FF00, 0xFF0000),
    ).encode()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                val earlier = requests.getOrPut(path) { AtomicInteger() }.getAndIncrement()
                val (type, body) = when {
                    path.endsWith(".png") -> "image/png" to poster
                    path.endsWith(BROKEN) || earlier == 0 -> "image/gif" to TRUNCATED_GIF
                    else -> "image/gif" to animated
                }
                exchange.responseHeaders.add("Content-Type", type)
                exchange.sendResponseHeaders(HTTP_OK, body.size.toLong())
                exchange.responseBody.write(body)
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }

    @Before
    fun loadImagesWithThePlatformDecoder() {
        RefusingMovie.reset()
        poster
        val counting = object : EventListener {
            override fun onStart(request: ImageRequest) { loads.incrementAndGet() }
        }
        Coil.setImageLoader(ImageLoader.Builder(context).components { add(ImageDecoderDecoder.Factory()) }.eventListener(counting).build())
    }

    @After
    fun stop() {
        Coil.reset()
        server.stopAndAwaitHandlers()
    }

    @Test
    fun `a GIF that cannot play but whose poster loads reports a decoded still and never completes (ADR 0259)`() {
        play(listOf(url(BROKEN), url("png")))
        stepUntil("the poster was never shown") { readies.get() > 0 }
        repeat(QUIET_FRAMES) { frame() }
        assertTrue("the poster was not reported as a still", stills.get() > 0)
        assertEquals("a still reported a completion", 0, completions.get())
    }

    @Test
    fun `a GIF fallback that animates reports no still (ADR 0259)`() {
        play(listOf(url("gif")))
        stepUntil("the animated fallback was never shown") { readies.get() > 0 }
        repeat(QUIET_FRAMES) { frame() }
        assertTrue("the fallback did not download the animation", requests.values.single().get() >= 2)
        assertEquals("an animated fallback was reported as a still", 0, stills.get())
    }

    @Test
    fun `pausing and resuming the last-resort GIF player does not load it again (ADR 0238)`() {
        play(listOf(url("gif")))
        stepUntil("the animated fallback was never shown") { readies.get() > 0 }
        repeat(QUIET_FRAMES) { frame() }
        val loadsWhilePlaying = loads.get()

        playing = false
        repeat(QUIET_FRAMES) { frame() }
        playing = true
        repeat(QUIET_FRAMES) { frame() }

        assertEquals(loadsWhilePlaying, loads.get())
    }

    private fun play(locations: List<String>) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            Box(Modifier.size(100.dp)) {
                ViewerGifPlayer(
                    SourceKey.PIXIV, locations, Modifier.fillMaxSize(),
                    controls = ViewerRendererControls(
                        isActive = true, isPlaying = playing, showControls = false, loopPlayback = false,
                        playbackRate = 1f, restartRequest = 0L, loadGeneration = 0L,
                    ),
                    events = ViewerRendererEvents.feedCard(onDurationKnown = {}).copy(
                        onReady = { readies.incrementAndGet() },
                        onPlaybackCompleted = { completions.incrementAndGet() },
                        onDecodedStill = { stills.incrementAndGet() },
                    ),
                )
            }
        }
    }

    private fun url(suffix: String) = "http://127.0.0.1:${server.address.port}/${UUID.randomUUID()}.$suffix"

    private fun frame() {
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        Thread.sleep(2L)
    }

    private fun stepUntil(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            frame()
        }
    }

    private companion object {
        const val SIDE = 8
        const val HTTP_OK = 200
        const val WAIT_MS = 20_000L
        const val QUIET_FRAMES = 100
        const val POSTER_COLOR = 0xFF0000FF.toInt()
        const val BROKEN = "broken.gif"
    }
}
