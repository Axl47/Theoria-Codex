package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import com.theoriacodex.app.media.findTinyGifFrameDelays
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.GifFrameIndex
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.decodeAll
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.retimeGifForMovie
import com.theoriacodex.app.media.spool.MediaSpool
import com.theoriacodex.app.media.spool.ScriptedMediaHost
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import com.theoriacodex.app.media.spool.SpoolLease
import com.theoriacodex.app.media.spool.SpoolOrigin
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolRequest
import com.theoriacodex.app.media.spool.SpoolView
import com.theoriacodex.app.media.spool.startPath
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    private val display = ViewerGifRecord(start)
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
    fun `a neighbour whose file completes records its load while it is still a neighbour, though it indexed only frame 1 (ADR 0238)`() =
        playback(gif, holdAt = Long.MAX_VALUE) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(false), start, shown::add) { it } }
            until { start.hasLoaded && shown.isNotEmpty() }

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
            assertEquals(0, display.shownFrame(old.source))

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
            paint(old, 1)
            assertEquals(0, display.shownFrame(old.source))
            load.cancel()
        }
    }

    @Test
    fun `a 4K canvas streams, and a canvas over the decoder's 12 MP limit shows no player, records a rejection before frame 1 and is kept from the complete-file decoder (ADR 0231, 0238)`() {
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
            var completeFileDecodes = 0
            val decoded = streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { bytes -> bytes.also { completeFileDecodes++ } }

            assertNull(decoded)
            assertEquals(0, completeFileDecodes)
            assertTrue(shown.none { it != null })
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
            assertEquals(MediaDecoder.STREAMING, start.decoder)
        }
    }

    @Test
    fun `a GIF whose structure the block walker rejects before frame 1 gets no early frame from streaming or the complete-file decoder (ADR 0231, 0235, 0238)`() {
        val broken = gif.copyOf().also { it[firstBlockOffset(it)] = UNKNOWN_BLOCK }
        playback(broken, holdAt = Long.MAX_VALUE) { _, lease ->
            var completeFileDecodes = 0
            val decoded = streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { bytes -> bytes.also { completeFileDecodes++ } }

            assertNull(decoded)
            assertEquals(0, completeFileDecodes)
            assertTrue(shown.none { it != null })
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
        }
    }

    @Test
    fun `a damaged block that arrives in the same spool update as the rest of frame 1 drops the player before it paints, while the download continues, and records a rejection before frame 1 (ADR 0238)`() =
        runBlocking(Dispatchers.IO) {
            withTimeout(TIMEOUT_MS) {
                val frameEnd = firstFrameEnd(gif)
                val corrupt = gif.copyOf().also { it[frameEnd.toInt()] = UNKNOWN_BLOCK } + ByteArray(TRAILING_BYTES)
                val completeFile = temporary.newFile("s59.gif").apply { writeBytes(corrupt) }
                val views = MutableStateFlow(SpoolView(1L, frameEnd - 1, corrupt.size.toLong(), null))
                val ready = CompletableDeferred<File>()
                val stream = ViewerGifStream(
                    path = MediaStartPath.NETWORK,
                    currentView = { views.value },
                    views = views,
                    readSpool = { view, position, buffer, offset, length ->
                        val count = minOf(length.toLong(), view.contiguousPrefix - position).toInt()
                        if (count <= 0) 0 else corrupt.copyInto(buffer, offset, position.toInt(), position.toInt() + count).let { count }
                    },
                    awaitFile = { ready.await().asCompleteViewerGif() },
                )
                val load = async { streamDecoded(stream, MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
                delay(POLL_MS * 4)
                assertEquals(frameEnd - 1, views.value.contiguousPrefix)
                assertTrue(shown.isEmpty())

                val singleJump = frameEnd + 16L
                views.value = views.value.copy(contiguousPrefix = singleJump)
                until { shown.size == 2 && shown.last() == null }
                val dropped = checkNotNull(shown.first())
                assertEquals(singleJump, views.value.contiguousPrefix)
                assertEquals(1, checkNotNull(dropped.timeline.value).frames.frameCount)
                assertNull(display.shownFrame(dropped.source))
                assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
                assertNull(views.value.outcome)
                assertTrue(load.isActive)

                views.value = views.value.copy(contiguousPrefix = corrupt.size.toLong(), outcome = SpoolOutcome.Complete)
                ready.complete(completeFile)
                assertNull(load.await())
                assertEquals(MediaDecoder.STREAMING, start.decoder)
            }
        }

    @Test
    fun `a frame the decoder cannot raster after frame 1 drops the player, records a rejection after frame 1 and takes the complete-file decoder (ADR 0238)`() {
        val corrupt = gif.copyOf().also { bytes -> secondFrameLzwStart(bytes).let { bytes[it] = ALL_BITS; bytes[it + 1] = ALL_BITS } }
        playback(corrupt, holdAt = Long.MAX_VALUE) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 2 }
            val streamed = checkNotNull(shown.last())
            assertNotNull(streamed.decodeFrame(0))
            paint(streamed)
            assertNull(start.streamRejection)
            assertNull(streamed.decodeFrame(1))

            assertEquals(corrupt.size, checkNotNull(load.await()).value.size)
            assertNull(shown.last())
            assertEquals(MediaStreamRejection.AFTER_FIRST_FRAME, start.streamRejection)
            assertEquals(MediaDecoder.MOVIE, start.decoder)
            paint(streamed, 1)
            assertEquals(0, display.shownFrame(streamed.source))
        }
    }

    @Test
    fun `neither a streamed GIF nor the complete-file decoder rewrites the spool file, even with tiny delays (ADR 0238)`() {
        val frames = List(3) { index -> FixtureFrame(0, 0, 4, 2, ByteArray(8) { index.toByte() }, delayCentiseconds = 0) }
        val tiny = FixtureGif(4, 2, frames, globalPalette = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF, 0)).encode()
        playback(tiny, holdAt = Long.MAX_VALUE) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add) { it } }
            until { start.hasLoaded && shown.lastOrNull()?.timeline?.value?.complete == true }

            assertArrayEquals(tiny, lease.awaitComplete().readBytes())
            load.cancel()
        }
        shown.clear()
        val corrupt = tiny.copyOf().also { bytes -> secondFrameLzwStart(bytes).let { bytes[it] = ALL_BITS; bytes[it + 1] = ALL_BITS } }
        playback(corrupt, holdAt = Long.MAX_VALUE) { _, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, decode = ::retimeGifForMovie) }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 2 }
            assertNull(checkNotNull(shown.last()).decodeFrame(1))

            val offered = checkNotNull(load.await()).value
            val input = GifInput { position, buffer, offset, length -> offered.copyInto(buffer, offset, position.toInt(), position.toInt() + length); length }
            assertEquals(emptyList<Long>(), findTinyGifFrameDelays(input, offered.size.toLong()))
            assertArrayEquals(corrupt, lease.awaitComplete().readBytes())
        }
    }

    @Test
    fun `a version restart after a rejection streams the new version and clears the rejection (ADR 0238)`() {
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
            val first = lease.view.transferId
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { it } }
            until { shown.isNotEmpty() && shown.last() == null }
            assertNotNull(start.streamRejection)
            assertEquals(first, lease.view.transferId)
            rejected.countDown()
            until { shown.lastOrNull()?.timeline?.value?.complete == true }

            val new = checkNotNull(shown.last())
            assertTrue(new.transferId > first)
            assertNull(start.streamRejection)
            assertEquals(MediaDecoder.STREAMING, start.decoder)
            assertArrayEquals(decodeAll(newer)[5].pixels, new.decodeFrame(5))
            assertTrue(load.isActive)
            load.cancel()
        }
    }

    @Test
    fun `two candidates over equal transfers tag their players apart, so a frame one paints never counts as the other's (ADR 0238)`() =
        playback(gif, holdAt = Long.MAX_VALUE) { _, lease ->
            val transfer = lease.view.transferId
            val first = ViewerGifStream(lease).streamed(transfer, MediaMotionStart.ADAPTIVE_GATE)
            val second = ViewerGifStream(lease).streamed(transfer, MediaMotionStart.ADAPTIVE_GATE)
            assertEquals(first.transferId, second.transferId)

            paint(first)

            assertNotEquals(first.source, second.source)
            assertEquals(0, display.shownFrame(first.source))
            assertNull(display.shownFrame(second.source))
        }

    @Test
    fun `a GIF whose trailer has arrived keeps playing when the bytes after its trailer stop arriving, instead of dropping the player (ADR 0238)`() {
        val trailing = gif + ByteArray(TRAILING_BYTES)
        val host = ScriptedMediaHost(trailing).apply {
            holdWholeAfter = gif.size.toLong()
            holdRanges = true
        }
        playback(host) { _, lease ->
            val indexed = { shown.lastOrNull()?.timeline?.value?.complete == true }
            val untilIndexed = flow { while (!indexed()) { emit(lease.view); delay(POLL_MS) } }
            val stream = ViewerGifStream(
                lease.startPath(), { lease.view }, merge(lease.views, untilIndexed), lease::read, { lease.awaitComplete().asCompleteViewerGif() }, idleTimeoutMs = IDLE_MS,
            )
            val load = async { streamDecoded(stream, MutableStateFlow(true), start, shown::add) { it } }
            until(indexed)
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
            assertNull(start.streamRejection)
            host.release()
            val decoded = load.await()

            assertNull(decoded)
            assertEquals(MediaStreamRejection.AFTER_FIRST_FRAME, start.streamRejection)
            paint(streamed, 1)
            assertEquals(0, display.shownFrame(streamed.source))
            assertSame(null, shown.lastOrNull())
            assertEquals(MediaDecoder.STREAMING, start.decoder)
            val fallback = spool.open(SpoolRequest(URL, emptyMap()), AdmissionRole.ACTIVE) { it.origin to it.awaitComplete().length() }
            assertEquals(SpoolOrigin.COMPLETE to corrupt.size.toLong(), fallback)
            assertEquals(1, host.requests.size)
        }
    }

    @Test
    fun `a spool file that can no longer be read ends the load with the read failure instead of a decoder rejection, and its player's later frames change nothing (ADR 0238)`() =
        playback(gif, holdAt = gif.size / 2L) { _, lease ->
            val load = async { runCatching { streamDecoded<ByteArray>(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { it } } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val streamed = checkNotNull(shown.last())
            paint(streamed)
            assertEquals(0, display.shownFrame(streamed.source))
            val files = temporary.root.walk().filter { it.isFile }.toList()
            assertTrue(files.isNotEmpty())
            files.forEach { check(it.delete()) }

            assertNull(streamed.decodeFrame(0))
            val failure = load.await().exceptionOrNull()

            assertTrue("$failure", failure is IOException)
            assertNull(start.streamRejection)
            assertNull(shown.last())
            paint(streamed, 1)
            assertEquals(0, display.shownFrame(streamed.source))
        }

    @Test
    fun `a frame the player decoded but never put on screen does not count as shown, and a publish after the player was dropped changes nothing (ADR 0227, 0238)`() {
        val corrupt = gif.copyOf().also { it[it.size - 2] = UNKNOWN_BLOCK }
        playback(corrupt, holdAt = corrupt.size / 2L) { host, lease ->
            val load = async { streamDecoded(ViewerGifStream(lease), MutableStateFlow(true), start, shown::add, display) { bytes -> bytes } }
            until { (shown.lastOrNull()?.timeline?.value?.frames?.frameCount ?: 0) >= 1 }
            val streamed = checkNotNull(shown.last())
            assertNotNull(streamed.decodeFrame(0))
            host.release()

            assertNull(load.await())
            assertNull(shown.last())
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
            paint(streamed)
            assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
            assertNull(display.shownFrame(streamed.source))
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
            until { shown.lastOrNull()?.timeline?.value?.complete == true || load.isCompleted }

            assertTrue("the download took $elapsedMs ms", elapsedMs > IDLE_MS * 2)
            assertTrue(load.isActive)
            assertEquals(true, shown.lastOrNull()?.timeline?.value?.complete)
            load.cancel()
        }
    }

    @Test
    fun `a download that makes no progress for the idle window ends the load, and its player's later frames change nothing (ADR 0238)`() {
        val host = ScriptedMediaHost(gif).apply {
            holdWholeAfter = gif.size / 2L
            holdRanges = true
        }
        playback(host) { _, lease ->
            val load = async { runCatching { streamDecoded(ViewerGifStream(lease, idleTimeoutMs = IDLE_MS), MutableStateFlow(true), start, shown::add, display) { it } } }
            until { shown.isNotEmpty() }
            val streamed = checkNotNull(shown.first())
            paint(streamed)
            assertEquals(0, display.shownFrame(streamed.source))
            val failure = load.await()

            assertTrue("${failure.exceptionOrNull()}", failure.exceptionOrNull() is IOException)
            assertFalse(start.hasLoaded)
            assertNull(lease.view.outcome)
            assertNull(shown.last())
            paint(streamed, 1)
            assertEquals(0, display.shownFrame(streamed.source))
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
            spool = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS, admission = MediaAdmission())
            try {
                spool.open(SpoolRequest(URL, emptyMap()), AdmissionRole.ACTIVE) { lease -> block(host, lease) }
            } finally {
                host.release()
                spool.awaitQuiescent()
            }
        }
    }

    private fun paint(gif: StreamedViewerGif, frame: Int = 0) = display.streamedWriter(gif.source).publish(frame, partial = false)

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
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
        const val OVERSIZE_HEIGHT = 3_277
        const val NEWER_VERSION = "\"v2\""
        const val STALLED_PAST_FRAME = 1_000L
        const val PADDING_BLOCKS = 4_096
        const val MAX_SUB_BLOCK = 255
        const val SLOW_PADDING_BLOCKS = 960
        const val PACE_BYTES = 16L * 1024
        const val PACE_CHUNK_MS = 60L
        const val HELD_CHUNK_MS = 500L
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
