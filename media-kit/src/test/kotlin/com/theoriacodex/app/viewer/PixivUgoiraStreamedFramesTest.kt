package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.spool.SpoolOutcome
import com.theoriacodex.app.media.spool.SpoolRestartedException
import com.theoriacodex.app.media.spool.SpoolView
import java.io.File
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PixivUgoiraStreamedFramesTest {
    private val a = ZipPart("a.jpg", Random(3).nextBytes(500))
    private val b = ZipPart("b.jpg", Random(4).nextBytes(600))
    private val specs = listOf(UgoiraFrameSpec(a.name, 50), UgoiraFrameSpec(b.name, 50))

    @Test
    fun `a frame is handed over from the growing prefix as soon as its bytes arrive, without waiting for the archive (ADR 0239)`() = runTest {
        val archive = FakeArchive(buildZip(listOf(a, b)))
        val frames = streamed(archive)
        val pending = async { frames.frame(specs[0]) }
        archive.grow(archive.end(a.name) - 1)
        runCurrent()
        assertFalse(pending.isCompleted)

        archive.grow(archive.end(a.name))

        assertArrayEquals(a.bytes, pending.await())
        assertTrue(frames.streamed)
        assertEquals(0, archive.completions)
    }

    @Test
    fun `an entry that arrives before the one asked for is kept for its own turn (ADR 0239)`() = runTest {
        val archive = FakeArchive(buildZip(listOf(b, a)))
        val frames = streamed(archive)
        archive.grow(archive.end(b.name))
        val first = async { frames.frame(specs[0]) }
        runCurrent()
        assertFalse(first.isCompleted)

        archive.grow(archive.end(a.name))

        assertArrayEquals(a.bytes, first.await())
        assertArrayEquals(b.bytes, frames.frame(specs[1]))
    }

    @Test
    fun `an archive with data descriptors waits for completion and reads through the central directory (ADR 0239)`() = runTest {
        val archive = FakeArchive(buildZip(listOf(a, b), ZipLayout.DESCRIPTOR_DEFLATED))
        val frames = streamed(archive)
        val pending = async { frames.frame(specs[0]) }
        archive.grow(archive.bytes.size.toLong())
        runCurrent()
        assertFalse(pending.isCompleted)

        archive.finish()

        assertArrayEquals(centralDirectory(a.name), pending.await())
        assertFalse(frames.streamed)
        assertEquals(1, archive.completions)
    }

    @Test
    fun `an archive already complete when decoding starts reads through the central directory (ADR 0239)`() = runTest {
        val archive = FakeArchive(buildZip(listOf(a, b))).apply { finish() }
        val frames = streamed(archive)

        assertArrayEquals(centralDirectory(a.name), frames.frame(specs[0]))
        assertFalse(frames.streamed)
    }

    @Test
    fun `a transfer restart stops the decode before any byte of the new version is read (ADR 0239)`() = runTest {
        val archive = FakeArchive(buildZip(listOf(a, b)))
        val frames = streamed(archive)
        archive.grow(archive.end(a.name))
        assertArrayEquals(a.bytes, frames.frame(specs[0]))

        archive.restart(buildZip(listOf(b, a)))
        archive.grow(archive.bytes.size.toLong())

        assertThrows(SpoolRestartedException::class.java) { runBlockingFrame(frames, specs[1]) }
        assertEquals(setOf(1L), archive.readTransfers)
    }

    @Test
    fun `a restart while a later frame waits for the complete file stops the decode, so frames of two versions never mix (ADR 0239)`() = runTest {
        val mixed = buildZip(listOf(a, ZipPart(b.name, b.bytes, descriptor = true)))
        val archive = FakeArchive(mixed)
        val frames = streamed(archive)
        archive.grow(archive.end(a.name))
        assertArrayEquals(a.bytes, frames.frame(specs[0]))
        archive.grow(mixed.size.toLong())
        val pending = async { runCatching { frames.frame(specs[1]) } }
        runCurrent()
        assertEquals(1, archive.completions)
        assertFalse(pending.isCompleted)

        archive.restart(buildZip(listOf(a, b)))
        archive.finish()

        assertTrue(pending.await().exceptionOrNull() is SpoolRestartedException)
    }

    @Test
    fun `finishing a streamed decode waits for the complete file and opens it through the central directory (ADR 0239)`() = runTest {
        val archive = FakeArchive(buildZip(listOf(a, b)))
        val frames = streamed(archive)
        archive.grow(archive.bytes.size.toLong())
        assertArrayEquals(a.bytes, frames.frame(specs[0]))
        assertArrayEquals(b.bytes, frames.frame(specs[1]))
        val finishing = async { frames.finish() }
        runCurrent()
        assertFalse(finishing.isCompleted)

        archive.finish()
        finishing.await()

        assertTrue(frames.readsComplete)
        assertEquals(1, archive.completions)
        assertEquals(listOf(a.name, b.name), checkedAgainstDirectory)
    }

    @Test
    fun `a download that fails before a frame arrives fails that frame (ADR 0239)`() = runTest {
        val archive = FakeArchive(buildZip(listOf(a, b)))
        val frames = streamed(archive)
        val pending = async { runCatching { frames.frame(specs[0]) } }
        runCurrent()

        archive.fail()

        assertTrue(pending.await().exceptionOrNull() is IOException)
    }

    private fun TestScope.runBlockingFrame(frames: StreamedUgoiraFrames, spec: UgoiraFrameSpec): ByteArray {
        val result = async { runCatching { frames.frame(spec) } }
        runCurrent()
        return result.getCompleted().getOrThrow()
    }

    private val checkedAgainstDirectory = mutableListOf<String>()

    private fun streamed(archive: FakeArchive) = StreamedUgoiraFrames(archive, specs) {
        object : CompleteUgoiraFrames {
            override suspend fun frame(spec: UgoiraFrameSpec) = centralDirectory(spec.fileName)

            override fun holds(entry: UgoiraZipEntry) = checkedAgainstDirectory.add(entry.name)

            override fun close() = Unit
        }
    }

    private fun centralDirectory(name: String) = "central:$name".toByteArray()

    private class FakeArchive(var bytes: ByteArray) : GrowingUgoiraArchive {
        val state = MutableStateFlow(SpoolView(1, 0, bytes.size.toLong(), null))
        var completions = 0
        val readTransfers = mutableSetOf<Long>()
        override val views: Flow<SpoolView> get() = state

        override fun read(view: SpoolView, position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (state.value.transferId != view.transferId) throw SpoolRestartedException()
            readTransfers += view.transferId
            val count = minOf(length.toLong(), view.contiguousPrefix - position).toInt()
            if (count <= 0) return -1
            bytes.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
            return count
        }

        override suspend fun complete(): File {
            completions++
            val done = state.first { it.outcome != null }
            if (done.outcome != SpoolOutcome.Complete) throw IOException("failed")
            return File("complete.zip")
        }

        fun grow(to: Long) {
            state.value = state.value.copy(contiguousPrefix = to)
        }

        fun finish() {
            state.value = state.value.copy(contiguousPrefix = bytes.size.toLong(), outcome = SpoolOutcome.Complete)
        }

        fun fail() {
            state.value = state.value.copy(outcome = SpoolOutcome.Failed)
        }

        fun restart(next: ByteArray) {
            bytes = next
            state.value = SpoolView(state.value.transferId + 1, 0, next.size.toLong(), null)
        }

        fun end(name: String): Long {
            var offset = 0
            while (true) {
                val nameLength = u16(offset + 26)
                val entryName = bytes.copyOfRange(offset + 30, offset + 30 + nameLength).decodeToString()
                val end = offset + 30 + nameLength + u16(offset + 28) + (u16(offset + 18) or (u16(offset + 20) shl 16))
                if (entryName == name) return end.toLong()
                offset = end
            }
        }

        private fun u16(at: Int) = (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)
    }
}
