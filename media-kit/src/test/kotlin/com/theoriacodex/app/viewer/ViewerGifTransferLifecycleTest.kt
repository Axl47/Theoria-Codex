package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.gif.FixtureFrame
import com.theoriacodex.app.media.gif.FixtureGif
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.GifDecodeException
import com.theoriacodex.app.media.gif.GifFrameIndex
import com.theoriacodex.app.media.gif.GifInput
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.PreparedGifFile
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerGifTransferLifecycleTest {
    @get:Rule val temporary = TemporaryFolder()
    private val gifA = randomGif(81, 20, 16, 12, 32, FrameOptions(disposals = listOf(0, 1, 2))).encode()
    private val gifB = randomGif(82, 20, 16, 12, 32, FrameOptions(disposals = listOf(0, 1, 2))).encode()

    @Test
    fun `a blocking index IOException from a replaced transfer hands over to the live transfer, while the same error on the live transfer ends the load (ADR 0238)`() =
        runBlocking(Dispatchers.IO) {
            withTimeout(TIMEOUT_MS) {
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val threw = CountDownLatch(1)
                val liveView = AtomicReference(SpoolView(1L, gifA.size.toLong(), gifA.size.toLong(), null))
                val views = MutableStateFlow(liveView.get())
                val complete = CompletableDeferred<PreparedGifFile>()
                val shown = CopyOnWriteArrayList<StreamedViewerGif?>()
                val stream = ViewerGifStream(
                    path = MediaStartPath.NETWORK,
                    currentView = liveView::get,
                    views = views,
                    readSpool = { view, position, buffer, offset, length ->
                        if (view.transferId == 1L) {
                            entered.countDown()
                            release.await(TIMEOUT_S, TimeUnit.SECONDS)
                            threw.countDown()
                            throw IOException("transfer 1 part vanished")
                        }
                        copyPrefix(gifB, view, position, buffer, offset, length)
                    },
                    awaitPreparedGif = { complete.await() },
                    clock = { 0L },
                )
                val load = async { streamDecoded(stream, MutableStateFlow(true), start = null, show = shown::add) { it } }
                assertTrue(entered.await(TIMEOUT_S, TimeUnit.SECONDS))

                val nextView = SpoolView(2L, gifB.size.toLong(), gifB.size.toLong(), SpoolOutcome.Complete)
                liveView.set(nextView)
                release.countDown()
                assertTrue(threw.await(TIMEOUT_S, TimeUnit.SECONDS))
                kotlinx.coroutines.delay(SETTLE_MS)
                assertTrue("stale IOException must not end the load before views emits transfer 2", load.isActive)

                views.value = nextView
                val bFile = temporary.newFile("s56-b.gif").apply { writeBytes(gifB) }
                complete.complete(PreparedGifFile(bFile, playsFromFile = false))
                while (shown.lastOrNull()?.transferId != 2L || shown.lastOrNull()?.timeline?.value?.complete != true) {
                    kotlinx.coroutines.delay(POLL_MS)
                }
                assertTrue(load.isActive)
                assertEquals(2L, checkNotNull(shown.last()).transferId)
                load.cancelAndJoin()

                val liveViews = MutableStateFlow(SpoolView(1L, gifA.size.toLong(), gifA.size.toLong(), null))
                val failing = ViewerGifStream(
                    path = MediaStartPath.NETWORK,
                    currentView = { liveViews.value },
                    views = liveViews,
                    readSpool = { _, _, _, _, _ -> throw IOException("live index unreadable") },
                    awaitPreparedGif = { CompletableDeferred<PreparedGifFile>().await() },
                    clock = { 0L },
                )
                val failed = runCatching { streamDecoded(failing, MutableStateFlow(true), start = null, show = {}) { it } }
                assertTrue("${failed.exceptionOrNull()}", failed.exceptionOrNull() is IOException)
            }
        }

    @Test
    fun `a blocking read that throws IOException while the load is cancelled ends as cancellation instead of an error (ADR 0238)`() =
        runBlocking(Dispatchers.IO) {
            withTimeout(TIMEOUT_MS) {
                for (cancelFirst in listOf(true, false)) {
                    val entered = CountDownLatch(1)
                    val release = CountDownLatch(1)
                    val views = MutableStateFlow(SpoolView(1L, gifA.size.toLong(), gifA.size.toLong(), null))
                    val stream = ViewerGifStream(
                        path = MediaStartPath.NETWORK,
                        currentView = { views.value },
                        views = views,
                        readSpool = { _, _, _, _, _ ->
                            entered.countDown()
                            release.await(TIMEOUT_S, TimeUnit.SECONDS)
                            throw IOException("read failed during cancellation")
                        },
                        awaitPreparedGif = { CompletableDeferred<PreparedGifFile>().await() },
                        clock = { 0L },
                    )
                    var outcome: Result<ViewerGifDecoded<ByteArray>?>? = null
                    val job = async {
                        outcome = runCatching { streamDecoded(stream, MutableStateFlow(true), start = null, show = {}) { it } }
                    }
                    assertTrue(entered.await(TIMEOUT_S, TimeUnit.SECONDS))
                    if (cancelFirst) {
                        job.cancel()
                        release.countDown()
                    } else {
                        release.countDown()
                        job.cancel()
                    }
                    job.join()
                    val error = outcome?.exceptionOrNull()
                    if (cancelFirst) {
                        assertTrue("expected CancellationException, got $error", error == null || error is CancellationException)
                    } else {
                        assertTrue("expected CancellationException or IOException, got $error", error == null || error is CancellationException || error is IOException)
                    }
                }
            }
        }

    @Test
    fun `a raster read IOException or stale decode error from a replaced transfer hands over to the live transfer without stamping rejection (ADR 0238)`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val corrupt = gifA.copyOf().also { bytes -> secondFrameLzw(bytes).let { bytes[it] = ALL_BITS; bytes[it + 1] = ALL_BITS } }
            val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { testScheduler.currentTime }, log = MediaTimingLog(), trace = SilentTrace)
            val display = ViewerGifRecord(start)
            var liveView = SpoolView(1L, corrupt.size.toLong(), corrupt.size.toLong() + 32, null)
            val views = MutableStateFlow(liveView)
            val complete = CompletableDeferred<PreparedGifFile>()
            val shown = mutableListOf<StreamedViewerGif?>()
            var unreadable = false
            val stream = ViewerGifStream(
                path = MediaStartPath.NETWORK,
                currentView = { liveView },
                views = views,
                readSpool = { view, position, buffer, offset, length ->
                    if (unreadable && view.transferId == 1L) throw IOException("gone")
                    val bytes = if (view.transferId == 1L) corrupt else gifB
                    copyPrefix(bytes, view, position, buffer, offset, length)
                },
                awaitPreparedGif = { complete.await() },
                io = dispatcher,
                clock = { testScheduler.currentTime },
            )
            val load = async { streamDecoded(stream, MutableStateFlow(true), start, shown::add, display) { it } }
            runCurrent()
            val first = checkNotNull(shown.last())
            assertEquals(1L, first.transferId)

            assertNull(first.decodeFrame(1))
            assertTrue(first.failure.value is GifDecodeException)
            val nextView = SpoolView(2L, gifB.size.toLong(), gifB.size.toLong(), SpoolOutcome.Complete)
            liveView = nextView
            runCurrent()
            assertNull("stale GifDecodeException must not stamp rejection", start.streamRejection)
            assertTrue(load.isActive)

            views.value = nextView
            val bFile = temporary.newFile("self1-b.gif").apply { writeBytes(gifB) }
            complete.complete(PreparedGifFile(bFile, playsFromFile = false))
            runCurrent()

            assertTrue(load.isActive)
            assertEquals(2L, checkNotNull(shown.last()).transferId)
            assertNull(start.streamRejection)
            load.cancelAndJoin()

            val readViews = MutableStateFlow(SpoolView(1L, gifA.size.toLong(), gifA.size.toLong() + 32, null))
            val readShown = mutableListOf<StreamedViewerGif?>()
            val readComplete = CompletableDeferred<PreparedGifFile>()
            val readStream = ViewerGifStream(
                path = MediaStartPath.NETWORK,
                currentView = { readViews.value },
                views = readViews,
                readSpool = { view, position, buffer, offset, length ->
                    if (unreadable && view.transferId == 1L) throw IOException("disk error")
                    val bytes = if (view.transferId == 1L) gifA else gifB
                    copyPrefix(bytes, view, position, buffer, offset, length)
                },
                awaitPreparedGif = { readComplete.await() },
                io = dispatcher,
                clock = { testScheduler.currentTime },
            )
            val readLoad = async { streamDecoded(readStream, MutableStateFlow(true), start = null, show = readShown::add) { it } }
            runCurrent()
            val played = checkNotNull(readShown.last())
            unreadable = true
            assertNull(played.decodeFrame(0))
            assertTrue(played.failure.value is IOException)
            readViews.value = SpoolView(2L, gifB.size.toLong(), gifB.size.toLong(), SpoolOutcome.Complete)
            readComplete.complete(PreparedGifFile(bFile, playsFromFile = false))
            runCurrent()

            assertTrue(readLoad.isActive)
            assertEquals(2L, checkNotNull(readShown.last()).transferId)
            readLoad.cancelAndJoin()

            unreadable = false
            val liveReadViews = MutableStateFlow(SpoolView(1L, gifA.size.toLong(), gifA.size.toLong() + 32, null))
            val liveReadShown = mutableListOf<StreamedViewerGif?>()
            val liveReadStream = ViewerGifStream(
                path = MediaStartPath.NETWORK,
                currentView = { liveReadViews.value },
                views = liveReadViews,
                readSpool = { view, position, buffer, offset, length ->
                    if (unreadable) throw IOException("live raster disk error")
                    copyPrefix(gifA, view, position, buffer, offset, length)
                },
                awaitPreparedGif = { CompletableDeferred<PreparedGifFile>().await() },
                io = dispatcher,
                clock = { testScheduler.currentTime },
            )
            val liveReadLoad = async { runCatching { streamDecoded(liveReadStream, MutableStateFlow(true), start = null, show = liveReadShown::add) { it } } }
            runCurrent()
            val livePlayed = checkNotNull(liveReadShown.last())
            unreadable = true
            assertNull(livePlayed.decodeFrame(0))
            runCurrent()
            assertTrue(liveReadLoad.isCompleted)
            assertTrue("${liveReadLoad.await()}", liveReadLoad.await().exceptionOrNull() is IOException)
        }

    @Test
    fun `a terminal download failure is settled against the live transfer's newest committed bytes so a completed trailer keeps playing (ADR 0238)`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val views = MutableStateFlow(SpoolView(1L, endOfFrame(gifA, 1), gifA.size.toLong() + 64, null))
            val complete = CompletableDeferred<PreparedGifFile>()
            val shown = mutableListOf<StreamedViewerGif?>()
            val stream = ViewerGifStream(
                path = MediaStartPath.NETWORK,
                currentView = { views.value },
                views = views,
                readSpool = { view, position, buffer, offset, length ->
                    val bytes = if (view.transferId == 1L) gifA else gifB
                    copyPrefix(bytes, view, position, buffer, offset, length)
                },
                awaitPreparedGif = { complete.await() },
                io = dispatcher,
                clock = { testScheduler.currentTime },
            )
            val load = async { streamDecoded(stream, MutableStateFlow(true), start = null, show = shown::add) { it } }
            runCurrent()
            assertEquals(1L, checkNotNull(shown.last()).transferId)

            views.value = SpoolView(2L, gifB.size.toLong(), gifB.size.toLong() + 64, SpoolOutcome.Failed)
            complete.completeExceptionally(IOException("trailing bytes failed"))
            runCurrent()

            assertTrue(load.isActive)
            val live = checkNotNull(shown.last())
            assertEquals(2L, live.transferId)
            assertEquals(true, live.timeline.value?.complete)
            load.cancelAndJoin()
        }

    @Test
    fun `a replacement transfer starts with a cold Adaptive gate, keeps load-scoped promotion, and indexes only frame 1 while a neighbour (ADR 0238)`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val steady = FixtureGif(
                8, 8,
                List(12) { idx -> FixtureFrame(0, 0, 8, 8, ByteArray(64) { (idx % 4).toByte() }, delayCentiseconds = 25) },
                globalPalette = IntArray(4) { it * 0x404040 },
            ).encode()
            val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { testScheduler.currentTime }, log = MediaTimingLog(), trace = SilentTrace)
            val pages = MutableStateFlow(false)
            val views = MutableStateFlow(SpoolView(1L, endOfFrame(steady, 7), steady.size.toLong(), null))
            val complete = CompletableDeferred<PreparedGifFile>()
            val shown = mutableListOf<StreamedViewerGif?>()
            val stream = ViewerGifStream(
                path = MediaStartPath.NETWORK,
                currentView = { views.value },
                views = views,
                readSpool = { view, position, buffer, offset, length -> copyPrefix(steady, view, position, buffer, offset, length) },
                awaitPreparedGif = { complete.await() },
                io = dispatcher,
                clock = { testScheduler.currentTime },
            )
            val load = async { streamDecoded(stream, pages, start, shown::add) { it } }
            runCurrent()
            assertEquals(1, checkNotNull(shown.last()?.timeline?.value).frames.frameCount)
            assertEquals(AdmissionRole.NEXT_SWIPE, stream.role)

            views.value = SpoolView(2L, endOfFrame(steady, 7), steady.size.toLong(), null)
            runCurrent()
            assertEquals(2L, checkNotNull(shown.last()).transferId)
            assertEquals(1, checkNotNull(shown.last()?.timeline?.value).frames.frameCount)

            pages.value = true
            runCurrent()
            assertEquals(true, start.promoted)
            assertEquals(AdmissionRole.ACTIVE, stream.role)
            assertEquals(true, checkNotNull(shown.last()?.timeline?.value).moving)

            views.value = SpoolView(3L, endOfFrame(steady, 2), steady.size.toLong(), null)
            runCurrent()
            val replacement = checkNotNull(shown.last())
            assertEquals(3L, replacement.transferId)
            assertEquals(true, start.promoted)
            assertEquals(AdmissionRole.ACTIVE, stream.role)
            assertFalse("replacement must start with a cold Adaptive gate", checkNotNull(replacement.timeline.value).moving)
            load.cancelAndJoin()
        }

    @Test
    fun `randomized transfer restarts, read errors, rejections, idle stalls, promotions and cancellations keep every lifecycle invariant (ADR 0238)`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val bad = gifA.copyOf().also { bytes -> secondFrameLzw(bytes).let { bytes[it] = ALL_BITS; bytes[it + 1] = ALL_BITS } }
            val readyFile = temporary.newFile("rand.gif").apply { writeBytes(gifB) }
            for (seed in 0 until SEEDS) {
                val rng = Random(seed)
                val log = MediaTimingLog()
                val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { testScheduler.currentTime }, log = log, trace = SilentTrace)
                val display = ViewerGifRecord(start)
                val pages = MutableStateFlow(rng.nextBoolean())
                var currentBytes = if (rng.nextBoolean()) gifA else bad
                var transferId = 1L
                var failReadOnTransfer: Long? = null
                val views = MutableStateFlow(SpoolView(transferId, 0L, currentBytes.size.toLong() + 32, null))
                val complete = CompletableDeferred<PreparedGifFile>()
                val shown = mutableListOf<StreamedViewerGif?>()
                val stream = ViewerGifStream(
                    path = MediaStartPath.NETWORK,
                    currentView = { views.value },
                    views = views,
                    readSpool = { view, position, buffer, offset, length ->
                        if (failReadOnTransfer == view.transferId) throw IOException("injected seed=$seed")
                        copyPrefix(currentBytes, view, position, buffer, offset, length)
                    },
                    awaitPreparedGif = { complete.await() },
                    idleTimeoutMs = RANDOM_IDLE_MS,
                    io = dispatcher,
                    clock = { testScheduler.currentTime },
                )
                val load = async { runCatching { streamDecoded(stream, pages, start, shown::add, display) { it } } }
                runCurrent()
                var expectedEnded = false
                var idleElapsedMs = 0L
                for (step in 0 until STEPS_PER_SEED) {
                    if (!load.isActive) break
                    when (rng.nextInt(10)) {
                        0, 1, 2 -> {
                            val nextPrefix = minOf(currentBytes.size.toLong(), views.value.contiguousPrefix + rng.nextInt(32, 320))
                            if (nextPrefix != views.value.contiguousPrefix) {
                                views.value = views.value.copy(contiguousPrefix = nextPrefix)
                                idleElapsedMs = 0L
                            }
                        }
                        3 -> {
                            transferId += 1
                            currentBytes = if (rng.nextInt(3) == 0) bad else gifB
                            failReadOnTransfer = null
                            views.value = SpoolView(transferId, 0L, currentBytes.size.toLong() + 32, null)
                            idleElapsedMs = 0L
                        }
                        4 -> {
                            pages.value = !pages.value
                        }
                        5 -> {
                            shown.lastOrNull()?.let { gif ->
                                val published = display.streamedWriter(gif.source).publish(0, gif.partial)
                                if (gif.transferId < transferId) {
                                    assertFalse("seed=$seed step=$step retired writer accepted", published)
                                }
                                if (currentBytes === bad && gif.transferId == transferId) {
                                    gif.decodeFrame(1)
                                }
                            }
                        }
                        6 -> {
                            val doomed = transferId
                            failReadOnTransfer = doomed
                            transferId += 1
                            currentBytes = gifB
                            views.value = SpoolView(transferId, 0L, currentBytes.size.toLong() + 32, null)
                            idleElapsedMs = 0L
                        }
                        7 -> {
                            advanceTimeBy(RANDOM_IDLE_MS / 2)
                            idleElapsedMs += RANDOM_IDLE_MS / 2
                        }
                        8 -> {
                            advanceTimeBy(RANDOM_IDLE_MS)
                            idleElapsedMs += RANDOM_IDLE_MS
                        }
                        9 -> {
                            if (step >= STEPS_PER_SEED / 2) {
                                views.value = views.value.copy(contiguousPrefix = currentBytes.size.toLong(), outcome = SpoolOutcome.Complete)
                                idleElapsedMs = 0L
                                complete.complete(PreparedGifFile(readyFile, playsFromFile = false))
                            }
                        }
                    }
                    runCurrent()
                    if (idleElapsedMs >= RANDOM_IDLE_MS && shown.lastOrNull()?.timeline?.value?.complete != true) {
                        expectedEnded = true
                    }
                    if (!expectedEnded && !complete.isCompleted && failReadOnTransfer != transferId) {
                        assertTrue("seed=$seed step=$step unexpected load end: ${if (load.isCompleted) load.await() else null}", load.isActive)
                    }
                }
                val lastShownBeforeEnd = shown.lastOrNull()
                if (load.isActive) {
                    load.cancelAndJoin()
                    assertNull("seed=$seed cancel must drop shown player", shown.lastOrNull())
                    if (lastShownBeforeEnd != null) {
                        assertFalse("seed=$seed writer still live after cancel", display.streamedWriter(lastShownBeforeEnd.source).publish(0, false))
                    }
                } else {
                    val result = load.await()
                    val decoded = result.getOrNull()
                    if (decoded != null) {
                        assertEquals("seed=$seed Movie must carry final transfer", transferId, decoded.source.transferId)
                        assertEquals("seed=$seed Movie decoder", MediaDecoder.MOVIE, start.decoder)
                    } else {
                        assertNull("seed=$seed failed load must drop player", shown.lastOrNull())
                    }
                }
            }
        }

    private fun copyPrefix(bytes: ByteArray, view: SpoolView, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        val count = minOf(length.toLong(), view.contiguousPrefix - position, bytes.size - position).toInt()
        if (count <= 0) return 0
        bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
        return count
    }

    private fun endOfFrame(bytes: ByteArray, frame: Int): Long {
        val index = GifFrameIndex(GifInput { p, b, o, l -> bytes.copyInto(b, o, p.toInt(), p.toInt() + l); l })
        var end = 0L
        while (index.advance(end, inputComplete = false).frameCount <= frame) end += 1
        return end
    }

    private fun secondFrameLzw(bytes: ByteArray): Int {
        var position = endOfFrame(bytes, 0).toInt()
        if (bytes[position] == 0x21.toByte() && bytes[position + 1] == 0xF9.toByte()) position += 8
        val flags = bytes[position + 9].toInt()
        position += 10
        if (flags and 0x80 != 0) position += 3 * (2 shl (flags and 0x07))
        return position + 2
    }

    private companion object {
        const val TIMEOUT_S = 10L
        const val TIMEOUT_MS = 20_000L
        const val POLL_MS = 5L
        const val SETTLE_MS = 50L
        const val ALL_BITS: Byte = -1
        const val SEEDS = 250
        const val STEPS_PER_SEED = 24
        const val RANDOM_IDLE_MS = 1_000L
    }
}
