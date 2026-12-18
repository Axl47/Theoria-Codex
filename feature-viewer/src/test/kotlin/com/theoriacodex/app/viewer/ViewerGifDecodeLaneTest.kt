package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Color
import android.graphics.Movie
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifDecodeLaneTest {
    private val stuck = CountDownLatch(1)

    @After
    fun unstick() = stuck.countDown()

    @Test
    fun `a draw that has not finished holds up only its own GIF (ADR 0169)`() {
        val drawing = CountDownLatch(1)
        val seeking = ViewerGifFrameRenderer(SIDE, SIDE) { _, frame ->
            drawing.countDown()
            stuck.await()
            frame
        }
        val next = ViewerGifFrameRenderer(SIDE, SIDE) { bitmap, _ -> 0.also { bitmap.eraseColor(Color.GREEN) } }
        seeking.request(0L)
        assertTrue("the draw never started", drawing.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))

        next.request(0L)

        await("the other GIF waited for the stuck draw") { next.frame?.asAndroidBitmap()?.getPixel(0, 0) == Color.GREEN }
        assertNull(seeking.frame)
    }

    @Test
    @Config(application = Application::class, shadows = [SolidRedMovie::class])
    fun `the picture and the preview of one Movie share its lane, and another Movie has its own (ADR 0169)`() {
        val decoded = movie()
        decoded.lane.execute { stuck.await() }
        val picture = ViewerGifFrameRenderer.of(decoded)
        val preview = ViewerGifFrameRenderer.of(decoded)
        val next = ViewerGifFrameRenderer.of(movie())

        listOf(picture, preview, next).forEach { it.request(0L) }

        await("another Movie waited for this one's lane") { next.painted }
        assertNull(picture.frame)
        assertNull(preview.frame)
        stuck.countDown()
        await("the held renderers never drew") { picture.painted && preview.painted }
    }

    @Test
    fun `renderers of one GIF never draw at once, in any order of requests, refreshes and closes (ADR 0169)`() {
        val random = Random(SEED)
        repeat(ROUNDS) { round ->
            val gifs = List(GIFS) { Gif(random.nextLong()) }
            val renderers = gifs.flatMap { gif -> List(RENDERERS_PER_GIF) { gif.renderer() } }
            val closed = mutableSetOf<Int>()
            val asked = IntArray(renderers.size) { -1 }
            repeat(OPERATIONS) {
                val index = random.nextInt(renderers.size)
                val renderer = renderers[index].renderer
                when (random.nextInt(CHOICES)) {
                    0 -> renderer.close().also { closed += index }
                    1 -> renderer.refresh()
                    2 -> idleMain()
                    else -> random.nextInt(FRAMES).let { frame ->
                        renderer.request(frame.toLong())
                        asked[index] = frame
                    }
                }
            }
            renderers.indices.filter { it !in closed && asked[it] >= 0 }.forEach { index ->
                await("round $round: renderer $index never showed frame ${asked[index]}") { renderers[index].renderer.drawnFrame == asked[index] }
            }
            renderers.forEach { it.renderer.close() }
            gifs.forEach { it.drain() }
            gifs.forEach { gif -> assertEquals("round $round: two draws at once on one GIF", 0, gif.overlaps.get()) }
            val drawn = renderers.map { it.draws.get() }
            renderers.forEach { it.renderer.request(FRAMES.toLong()) }
            gifs.forEach { it.drain() }
            assertEquals("round $round: a closed renderer drew again", drawn, renderers.map { it.draws.get() })
        }
    }

    private class Gif(private val seed: Long) {
        val lane = ViewerGifLane()
        val overlaps = AtomicInteger()
        private val drawing = AtomicInteger()

        fun renderer(): Drawn {
            val draws = AtomicInteger()
            val renderer = ViewerGifFrameRenderer(SIDE, SIDE, lane = lane) { _, frame ->
                if (drawing.incrementAndGet() > 1) overlaps.incrementAndGet()
                draws.incrementAndGet()
                Thread.sleep(0L, (seed.mod(MAX_DRAW_NANOS) + frame).toInt())
                drawing.decrementAndGet()
                frame
            }
            return Drawn(renderer, draws)
        }

        fun drain() {
            val drained = CountDownLatch(1)
            lane.execute { drained.countDown() }
            assertTrue("the lane never drained", drained.await(TIMEOUT_MS, TimeUnit.MILLISECONDS))
        }
    }

    private class Drawn(val renderer: ViewerGifFrameRenderer, val draws: AtomicInteger)

    private fun movie(): ViewerGifDecoded<Movie> = ViewerGifDecoded.local(checkNotNull(Movie.decodeByteArray(ByteArray(0), 0, 0)))

    private fun await(failure: String, reached: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!reached()) {
            assertTrue(failure, System.currentTimeMillis() < deadline)
            idleMain()
            Thread.sleep(1L)
        }
    }

    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    private companion object {
        const val SIDE = 4
        const val ROUNDS = 30
        const val GIFS = 3
        const val RENDERERS_PER_GIF = 2
        const val OPERATIONS = 80
        const val CHOICES = 12
        const val FRAMES = 6
        const val MAX_DRAW_NANOS = 500_000L
        const val TIMEOUT_MS = 10_000L
        const val SEED = 747
    }
}
