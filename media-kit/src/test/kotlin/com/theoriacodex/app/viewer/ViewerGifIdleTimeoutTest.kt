package com.theoriacodex.app.viewer

import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.PreparedGifFile
import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolView
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerGifIdleTimeoutTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `an idle timeout armed under one transfer does not fail or poison the load once the spool has moved on, and the next transfer still times out on its own window (ADR 0238)`() =
        runTest {
            val gif = randomGif(71, 16, 16, 6, 32, FrameOptions()).encode()
            var live = SpoolView(transferId = 1, contiguousPrefix = 10, totalLength = gif.size.toLong(), outcome = null)
            val views = MutableStateFlow(live)
            val complete = CompletableDeferred<PreparedGifFile>()
            val stream = fakeStream(gif, views, complete, StandardTestDispatcher(testScheduler)) { live }
            val load = async { runCatching { streamDecoded(stream, MutableStateFlow(true), start = null, show = {}) { it } } }
            runCurrent()

            advanceTimeBy(IDLE_MS - 1)
            runCurrent()
            assertTrue(load.isActive)

            live = SpoolView(transferId = 2, contiguousPrefix = 0, totalLength = gif.size.toLong(), outcome = null)
            advanceTimeBy(IDLE_MS)
            runCurrent()
            assertEquals(1L, views.value.transferId)
            assertTrue("transfer 1's timer failed or poisoned the load after the spool had moved to transfer 2", load.isActive)

            views.value = live
            runCurrent()
            advanceTimeBy(IDLE_MS - 1)
            runCurrent()
            assertTrue(load.isActive)

            advanceTimeBy(1)
            runCurrent()
            assertTrue(load.isCompleted)
            assertTrue(load.await().exceptionOrNull() is IOException)
        }

    @Test
    fun `an idle timeout stays armed while a rejected transfer waits for Complete, and follows a replacement transfer if one starts (ADR 0238)`() =
        runTest {
            val bad = randomGif(72, 16, 16, 4, 32, FrameOptions()).encode().also { it[firstBlock(it)] = UNKNOWN_BLOCK }
            val views = MutableStateFlow(SpoolView(transferId = 1, contiguousPrefix = bad.size.toLong(), totalLength = bad.size.toLong() + 100, outcome = null))
            val complete = CompletableDeferred<PreparedGifFile>()
            val stream = fakeStream(bad, views, complete, StandardTestDispatcher(testScheduler))
            val shown = mutableListOf<StreamedViewerGif?>()
            val load = async { runCatching { streamDecoded(stream, MutableStateFlow(true), start = null, show = shown::add) { it } } }
            runCurrent()
            assertEquals("transfer 1 must be rejected and waiting", listOf<StreamedViewerGif?>(null), shown)

            advanceTimeBy(IDLE_MS / 2)
            runCurrent()
            assertTrue(load.isActive)

            views.value = SpoolView(transferId = 2, contiguousPrefix = bad.size.toLong(), totalLength = bad.size.toLong() + 100, outcome = null)
            advanceTimeBy(IDLE_MS - 1)
            runCurrent()
            assertTrue("transfer 1's post-rejection idle window failed transfer 2 early", load.isActive)
            assertEquals("transfer 2 must be rejected and waiting", listOf<StreamedViewerGif?>(null, null), shown)

            advanceTimeBy(1)
            runCurrent()
            assertTrue(load.isCompleted)
            assertTrue(load.await().exceptionOrNull() is IOException)
        }

    @Test
    fun `a download that stalls past the idle window after its trailer keeps playing, and still times out if a later raster rejection needs Complete (ADR 0238)`() =
        runTest {
            val gif = randomGif(73, 16, 16, 4, 32, FrameOptions()).encode()
            val corrupt = gif.copyOf().also { bytes -> secondFrameLzw(bytes).let { bytes[it] = ALL_BITS; bytes[it + 1] = ALL_BITS } }
            val views = MutableStateFlow(SpoolView(transferId = 1, contiguousPrefix = corrupt.size.toLong(), totalLength = corrupt.size.toLong() + 50, outcome = null))
            val complete = CompletableDeferred<PreparedGifFile>()
            val shown = mutableListOf<StreamedViewerGif?>()
            val stream = fakeStream(corrupt, views, complete, StandardTestDispatcher(testScheduler))
            val load = async { runCatching { streamDecoded(stream, MutableStateFlow(true), start = null, show = shown::add) { it } } }
            runCurrent()
            val playing = checkNotNull(shown.last())
            assertEquals(true, playing.timeline.value?.complete)

            advanceTimeBy(IDLE_MS * 2)
            runCurrent()
            assertTrue(load.isActive)

            assertEquals(null, playing.decodeFrame(1))
            runCurrent()
            assertEquals(null, shown.last())
            assertTrue(load.isActive)

            advanceTimeBy(IDLE_MS)
            runCurrent()
            assertFalse(load.isActive)
            assertTrue(load.await().exceptionOrNull() is IOException)
        }

    private fun fakeStream(
        bytes: ByteArray,
        views: MutableStateFlow<SpoolView>,
        complete: CompletableDeferred<PreparedGifFile>,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        currentView: () -> SpoolView = { views.value },
    ): ViewerGifStream = ViewerGifStream(
        path = MediaStartPath.NETWORK,
        currentView = currentView,
        views = views,
        readSpool = { view, position, buffer, offset, length ->
            val count = minOf(length.toLong(), view.contiguousPrefix - position, bytes.size - position).toInt()
            if (count <= 0) 0 else bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count).let { count }
        },
        awaitPreparedGif = { complete.await() },
        idleTimeoutMs = IDLE_MS,
        io = dispatcher,
        clock = { 0L },
    )

    private fun firstBlock(bytes: ByteArray): Int {
        val flags = bytes[10].toInt()
        val palette = if (flags and 0x80 != 0) 3 * (2 shl (flags and 0x07)) else 0
        return 13 + palette
    }

    private fun secondFrameLzw(bytes: ByteArray): Int {
        val index = com.theoriacodex.app.media.gif.GifFrameIndex(
            com.theoriacodex.app.media.gif.GifInput { p, b, o, l -> bytes.copyInto(b, o, p.toInt(), p.toInt() + l); l },
        )
        var end = 0L
        while (index.advance(end, inputComplete = false).frameCount == 0) end += 1
        var position = end.toInt()
        if (bytes[position] == 0x21.toByte() && bytes[position + 1] == 0xF9.toByte()) position += 8
        val flags = bytes[position + 9].toInt()
        position += 10
        if (flags and 0x80 != 0) position += 3 * (2 shl (flags and 0x07))
        return position + 2
    }

    private companion object {
        const val IDLE_MS = 120_000L
        const val UNKNOWN_BLOCK: Byte = 0x55
        const val ALL_BITS: Byte = -1
    }
}
