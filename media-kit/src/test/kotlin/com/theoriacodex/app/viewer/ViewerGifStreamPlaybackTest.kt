package com.theoriacodex.app.viewer

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.GifFrameIndex
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.decodeAll
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolOrigin
import com.theoriacodex.app.media.spool.SpoolRequest
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
class ViewerGifStreamPlaybackTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gif = randomGif(51, 32, 24, 30, 64, FrameOptions(disposals = listOf(0, 1, 2))).encode()
    private val played = decodeAll(gif)
    private val shown = CopyOnWriteArrayList<StreamedViewerGif?>()
    private val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = MediaTimingLog(), trace = SilentTrace)
    private val poster = ViewerGifPoster(start, render = { ImageBitmap(1, 1) }, publish = { it() })
    private lateinit var spool: MediaSpool

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `the current page plays the arrived frames while the rest downloads, and after the end loops from the spool without another request (ADR 0238)`() =
        playback(gif, holdAt = gif.size / 2L) { host, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), poster, shown::add) { it } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 2 }
            val streamed = checkNotNull(shown.last())
            val partial = checkNotNull(streamed.timeline.value)
            assertFalse(partial.complete)
            assertTrue(partial.frames.frameCount < played.size)
            assertEquals(MediaMotionStart.ADAPTIVE_GATE, start.motionStart)
            assertEquals(MediaDecoder.STREAMING, start.decoder)

            host.release()
            until { start.hasLoaded && streamed.timeline.value?.complete == true }
            val requests = host.requests.size
            repeat(2) { played.indices.forEach { frame -> assertArrayEquals(played[frame].pixels, streamed.decodeFrame(frame)) } }

            assertEquals(requests, host.requests.size)
            assertEquals(listOf(streamed), shown.toList())
            assertTrue(load.isActive)
            load.cancel()
        }

    @Test
    fun `a download that restarts with another version drops the old player and plays the new transfer's bytes (ADR 0238)`() {
        val newer = randomGif(52, 32, 24, 30, 64, FrameOptions()).encode()
        val (older, frameEnd) = paddedAfterFirstFrame(gif)
        val oldShown = CountDownLatch(1)
        val stalledOnce: ScriptedMediaHost.() -> Unit = {
            stalls = 1
            stallAfter = frameEnd + STALLED_PAST_FRAME
            onRequest = { request, _ ->
                if (request.header("Range") != null && etag != NEWER_VERSION) {
                    oldShown.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    bytes = newer
                    etag = NEWER_VERSION
                }
            }
        }
        playback(older, holdAt = Long.MAX_VALUE, setup = stalledOnce) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), poster, shown::add) { it } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val old = checkNotNull(shown.last())

            val first = lease.view.transferId
            oldShown.countDown()
            lease.views.first { it.transferId > first }
            until { shown.lastOrNull()?.let { it !== old && it.timeline.value?.complete == true } == true }

            val new = checkNotNull(shown.last())
            assertEquals(old, shown.first())
            assertNull(shown[1])
            assertTrue(new.transferId > old.transferId)
            assertNull(old.decodeFrame(1))
            assertArrayEquals(decodeAll(newer)[5].pixels, new.decodeFrame(5))
            load.cancel()
        }
    }

    @Test
    fun `a file the streaming decoder rejects falls back to the complete-file decoder from the same download and drops the streamed player (ADR 0231, 0238)`() {
        val corrupt = gif.copyOf().also { it[it.size - 2] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = Long.MAX_VALUE) { host, lease ->
            val decoded = streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), poster, shown::add) { bytes -> bytes }

            assertEquals(corrupt.size, checkNotNull(decoded).size)
            assertSame(null, shown.last())
            assertEquals(MediaDecoder.MOVIE, start.decoder)
            assertEquals(1, host.requests.size)
        }
    }

    @Test
    fun `when the complete-file decoder rejects the file too, the load ends empty and keeps the download for the last fallback (ADR 0238)`() {
        val corrupt = gif.copyOf().also { it[it.size - 2] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = Long.MAX_VALUE) { host, lease ->
            val decoded = streamDecoded<ByteArray>(ViewerGifStream(lease), MutableStateFlow(true), poster, shown::add) { null }

            assertNull(decoded)
            assertSame(null, shown.lastOrNull())
            assertEquals(MediaDecoder.STREAMING, start.decoder)
            val fallback = spool.open(SpoolRequest(URL, emptyMap()), AdmissionRole.ACTIVE) { it.origin to it.awaitComplete().length() }
            assertEquals(SpoolOrigin.COMPLETE to corrupt.size.toLong(), fallback)
            assertEquals(1, host.requests.size)
        }
    }

    private fun paddedAfterFirstFrame(bytes: ByteArray): Pair<ByteArray, Long> {
        val index = GifFrameIndex(GifInput { position, buffer, offset, length ->
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + length)
            length
        })
        var end = 0L
        while (index.advance(end, inputComplete = false).frameCount == 0) end += 1
        val comment = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x21, 0xFE.toByte()))
            repeat(PADDING_BLOCKS) {
                write(MAX_SUB_BLOCK)
                write(ByteArray(MAX_SUB_BLOCK))
            }
            write(0)
        }.toByteArray()
        return bytes.copyOf(end.toInt()) + comment + bytes.copyOfRange(end.toInt(), bytes.size) to end
    }

    private fun playback(
        bytes: ByteArray,
        holdAt: Long,
        setup: ScriptedMediaHost.() -> Unit = {},
        block: suspend CoroutineScope.(ScriptedMediaHost, SpoolLease) -> Unit,
    ) = runBlocking(Dispatchers.IO) {
        withTimeout(TIMEOUT_MS) {
            val host = ScriptedMediaHost(bytes).apply { holdWholeAfter = holdAt }.apply(setup)
            spool = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS)
            spool.open(SpoolRequest(URL, emptyMap()), AdmissionRole.ACTIVE) { lease -> block(host, lease) }
            host.release()
        }
    }

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val UNKNOWN_BLOCK: Byte = 0x55
        const val NEWER_VERSION = "\"v2\""
        const val STALLED_PAST_FRAME = 1_000L
        const val PADDING_BLOCKS = 4_096
        const val MAX_SUB_BLOCK = 255
        const val STALL_MS = 200L
        const val POLL_MS = 5L
        const val TIMEOUT_MS = 20_000L
    }
}
