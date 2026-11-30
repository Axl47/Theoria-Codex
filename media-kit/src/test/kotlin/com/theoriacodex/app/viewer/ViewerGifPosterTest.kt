package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolRequest
import com.theoriacodex.app.media.spool.paddedGif
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ViewerGifPosterTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val old = paddedGif(delays = listOf(0, 1, 2, 0))
    private val new = paddedGif(delays = listOf(7, 1, 2, 0))
    private val oldFrame = ImageBitmap(1, 1)
    private val newFrame = ImageBitmap(2, 2)
    private val shown = CopyOnWriteArrayList<ImageBitmap?>()

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a download that restarts with another version clears the old frame 1 until the new version's arrives (ADR 0235)`() = restartTest { host, lease, poster ->
        val stream = ViewerGifStream(lease)
        val painter = launch { poster.follow(checkNotNull(stream.posterSteps())) { stream.transferId } }
        until { poster.frame === oldFrame }

        restart(host, lease, holdNewAt = 10L)
        until { poster.frame == null }
        lease.views.first { it.contiguousPrefix >= 10L }
        assertNull(poster.frame)
        host.release()
        until { poster.frame === newFrame }

        assertEquals(listOf(oldFrame, null, newFrame), shown.toList())
        painter.cancel()
    }

    @Test
    fun `an old version's frame 1 that finishes rendering after the restart is never shown (ADR 0235)`() {
        val rendering = CountDownLatch(1)
        val restarted = CountDownLatch(1)
        restartTest(render = { prefix ->
            if (prefix.contentEquals(old.firstFrame)) oldFrame.also { rendering.countDown(); restarted.await(LATCH_SECONDS, TimeUnit.SECONDS) } else newFrame
        }) { host, lease, poster ->
            val stream = ViewerGifStream(lease)
            val painter = launch { poster.follow(checkNotNull(stream.posterSteps())) { stream.transferId } }
            while (!rendering.await(0, TimeUnit.MILLISECONDS)) delay(POLL_MS)

            restart(host, lease, holdNewAt = Long.MAX_VALUE)
            restarted.countDown()
            until { poster.frame === newFrame }

            assertFalse(shown.any { it === oldFrame })
            painter.cancel()
        }
    }

    @Test
    fun `an old version's frame 1 is not handed to playback when the restarted download finishes before the painter sees the new version (ADR 0235)`() {
        val painterStuck = CompletableDeferred<Unit>()
        restartTest(publish = { change, poster ->
            change()
            if (poster.frame === oldFrame && !painterStuck.isCompleted) {
                painterStuck.complete(Unit)
                awaitCancellation()
            }
        }) { host, lease, poster ->
            val stream = ViewerGifStream(lease)
            val load = async { streamDecoded(stream, MutableStateFlow(false), poster, show = {}) { bytes -> bytes } }
            painterStuck.await()

            restart(host, lease, holdNewAt = Long.MAX_VALUE)
            until { checkNotNull(poster.start).hasLoaded }

            assertNull(poster.frame)
            load.cancel()
        }
    }

    @Test
    fun `an old version's frame 1 is not handed to playback when the painter is cancelled before its clear for the new version runs (ADR 0235)`() {
        val publications = AtomicInteger()
        val clearQueued = CompletableDeferred<Unit>()
        restartTest(publish = { change, _ ->
            if (publications.incrementAndGet() == 2) {
                clearQueued.complete(Unit)
                awaitCancellation()
            }
            change()
        }) { host, lease, poster ->
            val stream = ViewerGifStream(lease)
            val load = async { streamDecoded(stream, MutableStateFlow(false), poster, show = {}) { bytes -> bytes } }
            until { poster.frame === oldFrame }

            restart(host, lease, holdNewAt = 10L)
            clearQueued.await()
            host.release()
            until { checkNotNull(poster.start).hasLoaded }

            assertNull(poster.frame)
            load.cancel()
        }
    }

    @Test
    fun `the same frame 1 offered again keeps the painted frame, a different one repaints, and frame 1 is timed once from the prefix (ADR 0227, 0235)`() = runBlocking {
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

    @Test
    fun `a frame 1 that finishes rendering after playback took over is not kept, until the poster is reset (ADR 0238)`() = runBlocking {
        val poster = ViewerGifPoster(null, render = { ImageBitmap(2, 2) }, publish = { it() })
        poster.offer(byteArrayOf(1, 2, 3))
        poster.release()

        poster.offer(byteArrayOf(1, 2, 4))
        assertNull(poster.frame)

        poster.reset()
        poster.offer(byteArrayOf(1, 2, 5))
        assertNotNull(poster.frame)
    }

    private fun restartTest(
        render: (ByteArray) -> ImageBitmap? = { prefix -> if (prefix.contentEquals(old.firstFrame)) oldFrame else newFrame },
        publish: suspend (() -> Unit, ViewerGifPoster) -> Unit = { change, poster -> change(); shown += poster.frame },
        block: suspend CoroutineScope.(ScriptedMediaHost, SpoolLease, ViewerGifPoster) -> Unit,
    ) = runBlocking(Dispatchers.IO) {
        withTimeout(TIMEOUT_MS) {
            val host = ScriptedMediaHost(old.bytes).apply { holdWholeAfter = old.frameEnd + HELD_PAST_FRAME }
            lateinit var poster: ViewerGifPoster
            poster = ViewerGifPoster(MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = MediaTimingLog(), trace = SilentTrace), render = render, publish = { change -> publish(change, poster) })
            MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS)
                .open(SpoolRequest(URL, emptyMap()), AdmissionRole.VISIBLE_CARD) { lease -> block(host, lease, poster) }
            host.release()
        }
    }

    private suspend fun restart(host: ScriptedMediaHost, lease: SpoolLease, holdNewAt: Long) {
        val first = lease.view.transferId
        host.holdWholeAfter = holdNewAt
        host.bytes = new.bytes
        host.etag = "\"v2\""
        lease.role = AdmissionRole.ACTIVE
        lease.views.first { it.transferId > first }
    }

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val HELD_PAST_FRAME = 1_000L
        const val STALL_MS = 200L
        const val POLL_MS = 5L
        const val LATCH_SECONDS = 10L
        const val TIMEOUT_MS = 20_000L
    }
}

internal object SilentTrace : MediaTraceWriter {
    override fun begin(name: String, cookie: Int) = Unit
    override fun end(name: String, cookie: Int) = Unit
    override fun endAbandoned(name: String, cookie: Int) = Unit
    override fun endUnmeasured(name: String, cookie: Int) = Unit
}
