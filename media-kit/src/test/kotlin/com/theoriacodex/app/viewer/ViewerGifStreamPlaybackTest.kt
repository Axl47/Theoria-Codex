package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifFrameIndex
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.decodeAll
import com.theoriacodex.app.media.gif.extractFirstGifFramePrefix
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolOrigin
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolRequest
import java.io.ByteArrayOutputStream
import java.io.IOException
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
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
    private val display = ViewerGifDisplay(start)
    private lateinit var spool: MediaSpool

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `the current page plays the arrived frames while the rest downloads, and after the end loops from the spool without another request (ADR 0238)`() =
        playback(gif, holdAt = gif.size / 2L) { host, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { it } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 2 }
            val streamed = checkNotNull(shown.last())
            val partial = checkNotNull(streamed.timeline.value)
            assertFalse(partial.complete)
            assertTrue(partial.frames.frameCount < played.size)
            assertEquals(MediaMotionStart.ADAPTIVE_GATE, start.motionStart)
            assertEquals(MediaDecoder.STREAMING, start.decoder)
            assertArrayEquals(played[0].pixels, streamed.decodeFrame(0))
            assertArrayEquals(played[1].pixels, streamed.decodeFrame(1))
            assertTrue(lease.view.outcome == null && lease.view.contiguousPrefix < gif.size)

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
    fun `a neighbour whose file completes reports ready while it is still a neighbour, though it indexed only frame 1 (ADR 0238)`() =
        playback(gif, holdAt = Long.MAX_VALUE) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(false), start, shown::add) { it } }
            until { start.hasLoaded }

            assertEquals(1, checkNotNull(shown.last()?.timeline?.value).frames.frameCount)
            assertTrue(load.isActive)
            load.cancel()
        }

    @Test
    fun `a file that is already complete is shown after its header and frame 1 are indexed, before the rest is scanned (ADR 0238)`() =
        playback(gif, holdAt = Long.MAX_VALUE) { _, lease ->
            lease.views.first { it.outcome == SpoolOutcome.Complete }
            val framesWhenShown = CopyOnWriteArrayList<Int>()
            val partialWhenShown = CopyOnWriteArrayList<Boolean>()
            val load = async {
                streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, { gif ->
                    gif?.let {
                        framesWhenShown += it.timeline.value?.frames?.frameCount ?: -1
                        partialWhenShown += it.partial
                    }
                    shown.add(gif)
                }) { it }
            }
            until { shown.lastOrNull()?.timeline?.value?.complete == true }

            assertEquals(listOf(1), framesWhenShown.toList())
            assertEquals(listOf(false), partialWhenShown.toList())
            assertEquals(played.size, checkNotNull(shown.last()).timeline.value?.frames?.frameCount)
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
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { it } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val old = checkNotNull(shown.last())
            paint(old)
            assertNotNull(display.frameFor(old.source))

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
            assertNull(display.frameFor(old.source))
            paint(old)
            assertNull(display.frameFor(old.source))
            load.cancel()
        }
    }

    @Test
    fun `a file the streaming decoder rejects after frame 1 keeps that player on screen until the complete-file decoder from the same download is ready (ADR 0231, 0238)`() {
        val corrupt = gif.copyOf().also { it[it.size - 2] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size / 2L) { host, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val streamed = checkNotNull(shown.last())
            val held = checkNotNull(streamed.decodeFrame(0)).copyOf()
            paint(streamed)
            host.release()

            assertEquals(corrupt.size, checkNotNull(load.await()).value.size)
            assertEquals(listOf(streamed), shown.toList())
            val stopped = checkNotNull(streamed.timeline.value)
            assertTrue(stopped.stopped)
            assertFalse(stopped.stalled(stopped.playableUntilMs, playing = true))
            assertArrayEquals(held, streamed.decodeFrame(played.lastIndex))
            val kept = checkNotNull(display.frameFor(streamed.source))
            paint(streamed)
            assertSame(kept, display.frameFor(streamed.source))
            assertEquals(MediaStreamRejection.AFTER_FIRST_FRAME, start.streamRejection)
            assertEquals(MediaDecoder.MOVIE, start.decoder)
            assertEquals(1, host.requests.size)
        }
    }

    @Test
    fun `a 4K canvas streams, and a canvas over the decoder's 8 MP limit shows no player, records a rejection before frame 1 and takes the complete-file decoder (ADR 0238)`() {
        val uhd = withCanvas(gif, UHD_WIDTH, UHD_HEIGHT)
        playback(uhd, holdAt = Long.MAX_VALUE) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { it } }
            until { shown.lastOrNull()?.timeline?.value != null }

            assertEquals(UHD_WIDTH * UHD_HEIGHT, checkNotNull(shown.last()?.decodeFrame(0)).size)
            assertEquals(MediaDecoder.STREAMING, start.decoder)
            assertNull(start.streamRejection)
            load.cancel()
        }
        shown.clear()
        val oversize = withCanvas(gif, UHD_WIDTH, OVERSIZE_HEIGHT)
        playback(oversize, holdAt = Long.MAX_VALUE) { _, lease ->
            val decoded = streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { bytes -> bytes }

            assertEquals(oversize.size, checkNotNull(decoded).value.size)
            assertTrue(shown.none { it != null })
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
            assertEquals(MediaDecoder.MOVIE, start.decoder)
        }
    }

    @Test
    fun `a GIF whose structure the block walker rejects before frame 1 had no early frame from the old first-frame finder and gets none from streaming (ADR 0235, 0238)`() {
        val broken = gif.copyOf().also { it[firstBlockOffset(it)] = UNKNOWN_BLOCK }
        val finder = runCatching { extractFirstGifFramePrefix(GifInput { position, buffer, offset, length -> broken.copyInto(buffer, offset, position.toInt(), position.toInt() + length); length }, broken.size.toLong()) }
        assertTrue("${finder.exceptionOrNull()}", finder.exceptionOrNull() is GifDecodeException)
        playback(broken, holdAt = Long.MAX_VALUE) { _, lease ->
            val decoded = streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { bytes -> bytes }

            assertEquals(broken.size, checkNotNull(decoded).value.size)
            assertTrue(shown.none { it != null })
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
        }
    }

    @Test
    fun `a rejection after frame 1 that arrives in the same chunk as frame 1 keeps the player for frame 1 and records it as after frame 1 (ADR 0238)`() {
        val corrupt = gif.copyOf().also { it[firstFrameEnd(gif).toInt()] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size - 1L) { host, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
            until { shown.lastOrNull()?.timeline?.value?.stopped == true }
            assertNotNull(checkNotNull(shown.last()).decodeFrame(0))
            assertNull(start.streamRejection)
            paint(checkNotNull(shown.last()))
            until { start.streamRejection != null }
            host.release()

            assertEquals(corrupt.size, checkNotNull(load.await()).value.size)
            val kept = checkNotNull(shown.last())
            assertEquals(true, kept.timeline.value?.stopped)
            assertArrayEquals(played[0].pixels, kept.decodeFrame(played.lastIndex))
            assertEquals(MediaStreamRejection.AFTER_FIRST_FRAME, start.streamRejection)
        }
    }

    @Test
    fun `a frame the decoder cannot raster after frame 1 stops the player on the last good frame, which every later draw shows (ADR 0238)`() {
        val corrupt = gif.copyOf().also { bytes -> secondFrameLzwStart(bytes).let { bytes[it] = ALL_BITS; bytes[it + 1] = ALL_BITS } }
        playback(corrupt, holdAt = Long.MAX_VALUE) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 2 }
            val streamed = checkNotNull(shown.last())
            val first = checkNotNull(streamed.decodeFrame(0)).copyOf()
            paint(streamed)
            assertNull(streamed.decodeFrame(1))

            assertEquals(corrupt.size, checkNotNull(load.await()).value.size)
            assertEquals(true, streamed.timeline.value?.stopped)
            assertArrayEquals(first, streamed.decodeFrame(0))
            assertArrayEquals(first, streamed.decodeFrame(played.lastIndex))
            val canvas = checkNotNull(streamed.timeline.value)
            assertEquals(0, streamed.draw(Bitmap.createBitmap(canvas.width, canvas.height, Bitmap.Config.ARGB_8888), played.lastIndex))
            assertEquals(MediaStreamRejection.AFTER_FIRST_FRAME, start.streamRejection)
        }
    }

    @Test
    fun `a stopped player holds the frame the main canvas last showed, not a later frame the scrub preview decoded (ADR 0238)`() {
        val corrupt = gif.copyOf().also { it[it.size - 2] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size / 2L) { host, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) > PREVIEWED }
            val streamed = checkNotNull(shown.last())
            assertNotNull(streamed.decodeFrame(0))
            paint(streamed)
            assertArrayEquals(played[PREVIEWED].pixels, streamed.decodeFrame(PREVIEWED))
            host.release()

            assertEquals(corrupt.size, checkNotNull(load.await()).value.size)
            assertEquals(true, streamed.timeline.value?.stopped)
            assertArrayEquals(played[0].pixels, streamed.decodeFrame(played.lastIndex))
            val canvas = checkNotNull(streamed.timeline.value)
            assertEquals(0, streamed.draw(Bitmap.createBitmap(canvas.width, canvas.height, Bitmap.Config.ARGB_8888), PREVIEWED))
            assertEquals(MediaStreamRejection.AFTER_FIRST_FRAME, start.streamRejection)
        }
    }

    @Test
    fun `a version restart while a rejected player waits for the complete file drops that player and streams the new version (ADR 0238)`() {
        val newer = randomGif(52, 32, 24, 30, 64, FrameOptions()).encode()
        val (padded, frameEnd) = paddedAfterFirstFrame(gif)
        val older = padded.also { it[frameEnd.toInt()] = UNKNOWN_BLOCK }
        val rejected = CountDownLatch(1)
        playback(older, holdAt = Long.MAX_VALUE, setup = {
            stalls = 1
            stallAfter = frameEnd + STALLED_PAST_FRAME
            onRequest = { request, _ ->
                if (request.header("Range") != null && etag != NEWER_VERSION) {
                    rejected.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    bytes = newer
                    etag = NEWER_VERSION
                }
            }
        }) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { it } }
            until { shown.lastOrNull()?.timeline?.value?.stopped == true }
            val old = checkNotNull(shown.last())
            paint(old)
            until { start.streamRejection == MediaStreamRejection.AFTER_FIRST_FRAME }
            rejected.countDown()
            until { shown.lastOrNull()?.let { it !== old && it.timeline.value?.complete == true } == true }

            val new = checkNotNull(shown.last())
            assertEquals(listOf(old, null, new), shown.toList())
            assertTrue(new.transferId > old.transferId)
            assertNull(display.frameFor(old.source))
            paint(old)
            assertNull(display.frameFor(old.source))
            assertNull(start.streamRejection)
            assertEquals(MediaDecoder.STREAMING, start.decoder)
            assertArrayEquals(decodeAll(newer)[5].pixels, new.decodeFrame(5))
            assertTrue(load.isActive)
            load.cancel()
        }
    }

    @Test
    fun `after a version restart, the new transfer's rejection counts only frames it showed itself, not the old transfer's shown frame (ADR 0238)`() {
        val newest = randomGif(52, 32, 24, 30, 64, FrameOptions()).encode()
        val newer = newest.copyOf().also { it[firstFrameEnd(newest).toInt()] = UNKNOWN_BLOCK }
        val (padded, frameEnd) = paddedAfterFirstFrame(gif)
        val older = padded.also { it[frameEnd.toInt()] = UNKNOWN_BLOCK }
        val rejected = CountDownLatch(1)
        playback(older, holdAt = Long.MAX_VALUE, setup = {
            stalls = 1
            stallAfter = frameEnd + STALLED_PAST_FRAME
            onRequest = { request, _ ->
                if (request.header("Range") != null && etag != NEWER_VERSION) {
                    rejected.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    bytes = newer
                    etag = NEWER_VERSION
                }
            }
        }) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { it } }
            until { shown.lastOrNull()?.timeline?.value?.stopped == true }
            val old = checkNotNull(shown.last())
            paint(old)
            until { start.streamRejection == MediaStreamRejection.AFTER_FIRST_FRAME }
            rejected.countDown()

            val decoded = checkNotNull(load.await())
            val new = shown.filterNotNull().last()
            assertTrue(new.transferId > old.transferId)
            assertTrue(new.timeline.value?.stopped == true)
            assertNull(shown.last())
            assertEquals(new.source, decoded.source)
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
            assertNull(display.frameFor(decoded.source))
        }
    }

    @Test
    fun `two candidates over equal transfers tag their players apart, so one never shows the other's displayed frame (ADR 0238)`() =
        playback(gif, holdAt = Long.MAX_VALUE) { _, lease ->
            val transfer = lease.view.transferId
            val first = ViewerGifStream(lease).streamed(transfer, MediaMotionStart.ADAPTIVE_GATE)
            val second = ViewerGifStream(lease).streamed(transfer, MediaMotionStart.ADAPTIVE_GATE)
            assertEquals(first.transferId, second.transferId)

            paint(first)

            assertNotEquals(first.source, second.source)
            assertNotNull(display.frameFor(first.source))
            assertNull(display.frameFor(second.source))
        }

    @Test
    fun `a GIF whose trailer has arrived keeps playing when the bytes after its trailer stop arriving, instead of dropping the player (ADR 0238)`() {
        val trailing = gif + ByteArray(TRAILING_BYTES)
        val host = ScriptedMediaHost(trailing).apply {
            holdWholeAfter = gif.size.toLong()
            holdRanges = true
        }
        playback(host) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease, idleTimeoutMs = IDLE_MS), MutableStateFlow(true), start, shown::add) { it } }
            until { shown.lastOrNull()?.timeline?.value?.complete == true }
            delay(IDLE_MS * 3)

            assertTrue(load.isActive)
            assertFalse(start.hasLoaded)
            assertNull(lease.view.outcome)
            assertEquals(1, shown.size)
            assertArrayEquals(played.last().pixels, checkNotNull(shown.last()).decodeFrame(played.lastIndex))
            load.cancel()
        }
    }

    @Test
    fun `when the complete-file decoder rejects the file too, the load ends empty and keeps the download for the last fallback (ADR 0238)`() {
        val corrupt = gif.copyOf().also { it[it.size - 2] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size / 2L) { host, lease ->
            val load = async { streamDecoded<ByteArray>(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { null } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val streamed = checkNotNull(shown.last())
            paint(streamed)
            assertNotNull(display.frameFor(streamed.source))
            host.release()
            val decoded = load.await()

            assertNull(decoded)
            assertNull(display.frameFor(streamed.source))
            paint(streamed)
            assertNull(display.frameFor(streamed.source))
            assertSame(null, shown.lastOrNull())
            assertEquals(MediaDecoder.STREAMING, start.decoder)
            val fallback = spool.open(SpoolRequest(URL, emptyMap()), AdmissionRole.ACTIVE) { it.origin to it.awaitComplete().length() }
            assertEquals(SpoolOrigin.COMPLETE to corrupt.size.toLong(), fallback)
            assertEquals(1, host.requests.size)
        }
    }

    @Test
    fun `a spool file that can no longer be read ends the load with the read failure instead of stopping the player as a decoder rejection (ADR 0238)`() =
        playback(gif, holdAt = gif.size / 2L) { _, lease ->
            val load = async { runCatching { streamDecoded<ByteArray>(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { it } } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val streamed = checkNotNull(shown.last())
            val files = temporary.root.walk().filter { it.isFile }.toList()
            assertTrue(files.isNotEmpty())
            files.forEach { check(it.delete()) }

            assertNull(streamed.decodeFrame(0))
            val failure = load.await().exceptionOrNull()

            assertTrue("$failure", failure is IOException)
            assertNull(start.streamRejection)
            assertFalse(checkNotNull(streamed.timeline.value).stopped)
        }

    @Test
    fun `a frame the stopped player decoded but never put on screen does not count as shown, and a publish after the player was dropped changes nothing (ADR 0227, 0238)`() {
        val corrupt = gif.copyOf().also { it[it.size - 2] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size / 2L) { host, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val streamed = checkNotNull(shown.last())
            assertNotNull(streamed.decodeFrame(0))
            host.release()

            assertEquals(corrupt.size, checkNotNull(load.await()).value.size)
            assertTrue(streamed.timeline.value?.stopped == true)
            assertNull(shown.last())
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
            paint(streamed)
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
            assertNull(display.frameFor(streamed.source))
        }
    }

    @Test
    fun `a stopped player whose first frame read fails ends the load with the read failure instead of waiting for the complete file (ADR 0238)`() {
        val corrupt = gif.copyOf().also { it[firstFrameEnd(gif).toInt()] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size - 1L) { _, lease ->
            val load = async { runCatching { streamDecoded<ByteArray>(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { it } } }
            until { shown.lastOrNull()?.timeline?.value?.stopped == true }
            val stopped = checkNotNull(shown.last())
            val files = temporary.root.walk().filter { it.isFile }.toList()
            assertTrue(files.isNotEmpty())
            files.forEach { check(it.delete()) }

            assertNull(stopped.decodeFrame(0))
            val failure = load.await().exceptionOrNull()

            assertTrue("$failure", failure is IOException)
            assertNotEquals(MediaStreamRejection.AFTER_FIRST_FRAME, start.streamRejection)
        }
    }

    @Test
    fun `a read failure on a stopped player already counted as shown ends the load while the download is still held (ADR 0238)`() {
        val corrupt = gif.copyOf().also { it[firstFrameEnd(gif).toInt()] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size - 1L) { _, lease ->
            val load = async { runCatching { streamDecoded<ByteArray>(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { it } } }
            until { shown.lastOrNull()?.timeline?.value?.stopped == true }
            val stopped = checkNotNull(shown.last())
            paint(stopped)
            until { start.streamRejection == MediaStreamRejection.AFTER_FIRST_FRAME }
            val files = temporary.root.walk().filter { it.isFile }.toList()
            assertTrue(files.isNotEmpty())
            files.forEach { check(it.delete()) }

            assertNull(stopped.decodeFrame(0))
            assertTrue("${stopped.failure.value}", stopped.failure.value is IOException)
            val failure = withTimeoutOrNull(READ_FAILURE_EXIT_MS) { load.await() }?.exceptionOrNull()

            assertTrue("$failure", failure is IOException)
            assertNotEquals(SpoolOutcome.Complete, lease.view.outcome)
        }
    }

    @Test
    fun `a download slower than the idle window keeps playing as long as it keeps making progress (ADR 0238)`() {
        val (slow, _) = paddedAfterFirstFrame(gif, SLOW_PADDING_BLOCKS)
        val host = ScriptedMediaHost(slow, bytesPerSecond = PACE_BYTES * MILLIS_PER_SECOND / PACE_CHUNK_MS)
        playback(host) { _, lease ->
            val began = System.nanoTime()
            val load = async { streamDecoded(ViewerGifStream(lease, idleTimeoutMs = IDLE_MS), MutableStateFlow(true), start, shown::add) { it } }
            until { start.hasLoaded || load.isCompleted }
            val elapsedMs = (System.nanoTime() - began) / NANOS_PER_MILLI
            until { shown.last()?.timeline?.value?.complete == true || load.isCompleted }

            assertTrue("the download took $elapsedMs ms", elapsedMs > IDLE_MS * 2)
            assertTrue(load.isActive)
            assertEquals(true, shown.last()?.timeline?.value?.complete)
            load.cancel()
        }
    }

    @Test
    fun `a download that makes no progress for the idle window ends the load (ADR 0238)`() {
        val host = ScriptedMediaHost(gif).apply {
            holdWholeAfter = gif.size / 2L
            holdRanges = true
        }
        playback(host) { _, lease ->
            val failure = runCatching { streamDecoded(ViewerGifStream(lease, idleTimeoutMs = IDLE_MS), MutableStateFlow(true), start, shown::add) { it } }

            assertTrue("${failure.exceptionOrNull()}", failure.exceptionOrNull() is IOException)
            assertFalse(start.hasLoaded)
            assertNull(lease.view.outcome)
        }
    }

    private fun withCanvas(bytes: ByteArray, width: Int, height: Int) = bytes.copyOf().also {
        it[CANVAS_OFFSET] = width.toByte()
        it[CANVAS_OFFSET + 1] = (width shr Byte.SIZE_BITS).toByte()
        it[CANVAS_OFFSET + 2] = height.toByte()
        it[CANVAS_OFFSET + 3] = (height shr Byte.SIZE_BITS).toByte()
    }

    private fun firstBlockOffset(bytes: ByteArray): Int {
        val flags = bytes[SCREEN_FLAGS_OFFSET].toInt()
        val palette = if (flags and GLOBAL_PALETTE_FLAG != 0) RGB_BYTES * (2 shl (flags and PALETTE_SIZE_BITS)) else 0
        return SCREEN_DESCRIPTOR_END + palette
    }

    private fun firstFrameEnd(bytes: ByteArray): Long {
        val index = GifFrameIndex(GifInput { position, buffer, offset, length ->
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + length)
            length
        })
        var end = 0L
        while (index.advance(end, inputComplete = false).frameCount == 0) end += 1
        return end
    }

    private fun secondFrameLzwStart(bytes: ByteArray): Int {
        var position = firstFrameEnd(bytes).toInt()
        if (bytes[position] == EXTENSION && bytes[position + 1] == GRAPHIC_CONTROL) position += GRAPHIC_CONTROL_BYTES
        val flags = bytes[position + IMAGE_FLAGS_OFFSET].toInt()
        position += IMAGE_DESCRIPTOR_BYTES
        if (flags and GLOBAL_PALETTE_FLAG != 0) position += RGB_BYTES * (2 shl (flags and PALETTE_SIZE_BITS))
        return position + 2
    }

    private fun paddedAfterFirstFrame(bytes: ByteArray, blocks: Int = PADDING_BLOCKS): Pair<ByteArray, Long> {
        val end = firstFrameEnd(bytes)
        val comment = ByteArrayOutputStream().apply {
            write(byteArrayOf(0x21, 0xFE.toByte()))
            repeat(blocks) {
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
    ) = playback(ScriptedMediaHost(bytes).apply { holdWholeAfter = holdAt }.apply(setup), block)

    private fun playback(host: ScriptedMediaHost, block: suspend CoroutineScope.(ScriptedMediaHost, SpoolLease) -> Unit) = runBlocking(Dispatchers.IO) {
        withTimeout(TIMEOUT_MS) {
            spool = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS)
            spool.open(SpoolRequest(URL, emptyMap()), AdmissionRole.ACTIVE) { lease -> block(host, lease) }
            host.release()
        }
    }

    private fun paint(gif: StreamedViewerGif) = display.streamedWriter(gif.source).publish(ImageBitmap(1, 1), 0, partial = false)

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val READ_FAILURE_EXIT_MS = 3_000L
        const val PREVIEWED = 8
        const val UNKNOWN_BLOCK: Byte = 0x55
        const val TRAILING_BYTES = 64 * 1024
        const val ALL_BITS: Byte = -1
        const val EXTENSION: Byte = 0x21
        const val GRAPHIC_CONTROL: Byte = 0xF9.toByte()
        const val GRAPHIC_CONTROL_BYTES = 8
        const val IMAGE_DESCRIPTOR_BYTES = 10
        const val IMAGE_FLAGS_OFFSET = 9
        const val CANVAS_OFFSET = 6
        const val SCREEN_FLAGS_OFFSET = 10
        const val SCREEN_DESCRIPTOR_END = 13
        const val GLOBAL_PALETTE_FLAG = 0x80
        const val PALETTE_SIZE_BITS = 0x07
        const val RGB_BYTES = 3
        const val UHD_WIDTH = 3_840
        const val UHD_HEIGHT = 2_160
        const val OVERSIZE_HEIGHT = 2_185
        const val NEWER_VERSION = "\"v2\""
        const val STALLED_PAST_FRAME = 1_000L
        const val PADDING_BLOCKS = 4_096
        const val MAX_SUB_BLOCK = 255
        const val SLOW_PADDING_BLOCKS = 960
        const val PACE_BYTES = 16L * 1024
        const val PACE_CHUNK_MS = 60L
        const val MILLIS_PER_SECOND = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L
        const val IDLE_MS = 300L
        const val STALL_MS = 200L
        const val POLL_MS = 5L
        const val TIMEOUT_MS = 20_000L
    }
}

internal object SilentTrace : MediaTraceWriter {
    override fun begin(name: String, cookie: Int) = Unit
    override fun end(name: String, cookie: Int) = Unit
    override fun endAbandoned(name: String, cookie: Int) = Unit
    override fun endUnmeasured(name: String, cookie: Int) = Unit
}
