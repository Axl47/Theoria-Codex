package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.GifDelayPatch
import com.theoriacodex.app.media.PreparedGifFiles
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolAdoptionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val neighbour = SpoolRequest("$URL?neighbour", emptyMap())
    private val broken = gif(SMALL, seed = 1)
    private val repaired = gif(SMALL, seed = 2)
    private val host = ScriptedMediaHost(broken)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a clear that cannot delete files never lets a later open adopt them, whether an earlier run or this one wrote them (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        val earlier = leftByAnEarlierRun(directory, request)
        val spool = spool(directory)
        val written = spool.open(neighbour, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        spool.awaitQuiescent()

        readOnly(directory) {
            spool.clear()
            spool.awaitQuiescent()
        }

        assertTrue("the clear could delete neither file", earlier.isFile && written.isFile)
        assertNull("the clear dropped the downloaded entry", spool.audit().entries[neighbour.key])
        host.bytes = repaired
        assertDownloads(spool, request)
        assertDownloads(spool, neighbour)
    }

    @Test
    fun `retention that cannot delete an earlier run's file never lets a later open adopt it (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        val earlier = leftByAnEarlierRun(directory, request)
        val claimed = AtomicBoolean(false)
        lateinit var spool: MediaSpool
        spool = spool(
            directory,
            budget = SpoolBudget(maxFiles = 1),
            observer = { site, _, _ -> if (site == SpoolLockSite.RETAIN && spool.audit().ops[request.key] == "PURGE") claimed.set(true) },
        )
        spool.markCurrent(listOf(request.key, neighbour.key))
        spool.open(neighbour, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        spool.awaitQuiescent()
        assertTrue("both files are protected so far", earlier.isFile && !claimed.get())

        readOnly(directory) {
            spool.markCurrent(listOf(neighbour.key))
            spool.open(neighbour, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            spool.awaitQuiescent()
        }

        assertTrue("retention chose the earlier run's file and could not delete it", claimed.get() && earlier.isFile)
        host.bytes = repaired
        assertDownloads(spool, request)
    }

    @Test
    fun `a burial that cannot delete a doomed file the delay patch made fresh again never lets a later open adopt it (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        val spool = spool(directory)
        val (reader, held, release) = holdComplete(spool)
        val doomed = reader.awaitComplete()
        reader.discard(reader.view)
        assertEquals("the discard marked the doomed file stale", 0L, doomed.lastModified())
        patchDelays(reader)
        assertTrue("the delay patch made the doomed file fresh again", doomed.lastModified() > 0)

        readOnly(directory) {
            release.complete(Unit)
            held.await()
            spool.awaitQuiescent()
        }

        assertEquals(0, spool.audit().doomed)
        assertTrue("the burial could not delete the doomed file", doomed.isFile)
        host.bytes = repaired
        assertDownloads(spool, request)
    }

    @Test
    fun `a file this run downloaded is never adopted when the clock moves back between its staleness check and the new download (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        val clock = SteppedClock()
        val spool = spool(directory, clock = clock::now, observer = clock.observer)
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        spool.awaitQuiescent()
        host.bytes = repaired

        clock.expireUntilTheNextFence()
        assertDownloads(spool, request)

        assertTrue("the clock moved back before the new download looked at the file", clock.movedBack())
    }

    @Test
    fun `an earlier run's file is adopted once, and never again when the clock moves back after it went stale (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        leftByAnEarlierRun(directory, request)
        val clock = SteppedClock()
        val spool = spool(directory, clock = clock::now, observer = clock.observer)
        assertAdopts(spool, broken)
        spool.awaitQuiescent()
        host.bytes = repaired

        clock.expireUntilTheNextFence()
        assertDownloads(spool, request)

        assertTrue("the clock moved back before the new download looked at the file", clock.movedBack())
    }

    @Test
    fun `a file that appears at a key's path after this run first used the spool is never adopted (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        val spool = spool(directory)
        spool.open(neighbour, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        spool.awaitQuiescent()
        File(directory, request.key).writeBytes(broken)
        host.bytes = repaired

        assertDownloads(spool, request)
    }

    @Test
    fun `a restart serves a doomed file whose stale mark did not hold once, and a discard of that adopted file ends it (ADR 0237)`() =
        spoolTest {
            val directory = temporary.newFolder()
            val dying = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val (reader, _, _) = holdComplete(spool(directory, owner = dying), dying)
            val doomed = reader.awaitComplete()
            reader.discard(reader.view)
            patchDelays(reader)
            assertTrue("the mark did not hold", doomed.lastModified() > 0)
            host.bytes = repaired
            val restarted = spool(directory)

            val adopted = assertAdopts(restarted, broken)
            restarted.discard(adopted.first, adopted.second)

            assertDownloads(restarted, request)
            restarted.awaitQuiescent()
            assertAdopts(spool(directory), repaired)
            dying.cancel()
        }

    @Test
    fun `after process death the newest replacement is adopted and every doomed file before it is deleted unserved, even one the delay patch made fresh again (ADR 0237)`() =
        spoolTest {
            val directory = temporary.newFolder()
            val dying = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val first = spool(directory, owner = dying)
            val (plainReader, _, _) = holdComplete(first, dying)
            plainReader.discard(plainReader.view)
            host.bytes = gif(SMALL, seed = 3)
            val (generationReader, _, _) = holdComplete(first, dying)
            val doomedGeneration = generationReader.awaitComplete()
            generationReader.discard(generationReader.view)
            host.bytes = repaired
            val newest = first.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            patchDelays(generationReader)
            first.awaitQuiescent()
            assertTrue("the doomed generation is fresh again and newer than the replacement", doomedGeneration.lastModified() >= newest.lastModified())
            assertEquals(3, directory.list().orEmpty().size)
            val requestsBefore = host.requests.size

            assertAdopts(spool(directory), repaired)

            assertEquals("the restart sent no request", requestsBefore, host.requests.size)
            assertEquals(listOf(request.key), directory.list().orEmpty().toList())
            dying.cancel()
        }

    @Test
    fun `a download made after the first doomed file closed still outranks a later doomed generation the delay patch made fresh again (ADR 0237)`() =
        spoolTest {
            val directory = temporary.newFolder()
            val dying = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val first = spool(directory, owner = dying)
            val (plainReader, plainHeld, releasePlain) = holdComplete(first, dying)
            plainReader.discard(plainReader.view)
            host.bytes = gif(SMALL, seed = 3)
            val (generationReader, _, _) = holdComplete(first, dying)
            generationReader.discard(generationReader.view)
            releasePlain.complete(Unit)
            plainHeld.await()
            first.awaitQuiescent()
            host.bytes = repaired
            first.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            patchDelays(generationReader)
            first.awaitQuiescent()
            val requestsBefore = host.requests.size

            assertAdopts(spool(directory), repaired)

            assertEquals("the restart sent no request", requestsBefore, host.requests.size)
            assertEquals(listOf(request.key), directory.list().orEmpty().toList())
            dying.cancel()
        }

    @Test
    fun `adopting the newest of several earlier generations leaves only it under the plain name, so the next restart adopts the same bytes (ADR 0237)`() =
        spoolTest {
            val directory = temporary.newFolder()
            File(directory, "${request.key}.2.final").writeBytes(broken)
            File(directory, "${request.key}.3.final").writeBytes(repaired)

            assertAdopts(spool(directory), repaired)
            assertEquals(listOf(request.key), directory.list().orEmpty().toList())
            assertAdopts(spool(directory), repaired)

            assertEquals("no restart sent a request", 0, host.requests.size)
        }

    @Test
    fun `a fresh spool whose first operation is a clear that cannot delete an earlier run's file never adopts it (ADR 0237)`() = spoolTest {
        val directory = temporary.newFolder()
        val earlier = leftByAnEarlierRun(directory, request)
        val spool = spool(directory)

        readOnly(directory) {
            spool.clear()
            spool.awaitQuiescent()
        }

        assertTrue("the clear could not delete the file", earlier.isFile)
        host.bytes = repaired
        assertDownloads(spool, request)
    }

    private suspend fun assertDownloads(spool: MediaSpool, wanted: SpoolRequest) {
        val (origin, bytes) = spool.open(wanted, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }
        assertEquals("the open downloaded", SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
    }

    private suspend fun assertAdopts(spool: MediaSpool, expected: ByteArray): Pair<SpoolEntry, Long> =
        spool.open(request, AdmissionRole.ACTIVE) { lease ->
            assertEquals("the open found the file on disk", SpoolOrigin.COMPLETE, lease.origin)
            assertArrayEquals(expected, lease.awaitComplete().readBytes())
            lease.entry to lease.view.transferId
        }

    private fun leftByAnEarlierRun(directory: File, wanted: SpoolRequest): File = File(directory, wanted.key).apply {
        writeBytes(broken)
        assertTrue(setLastModified(System.currentTimeMillis() - EARLIER_RUN_MS))
    }

    private suspend fun patchDelays(reader: SpoolLease) {
        reader.awaitPreparedGif(
            PreparedGifFiles(patch = { file, _ ->
                file.setLastModified(System.currentTimeMillis())
                GifDelayPatch.PATCHED
            }),
        )
    }

    private suspend fun holdComplete(spool: MediaSpool, owner: CoroutineScope = scope): Triple<SpoolLease, Deferred<Unit>, CompletableDeferred<Unit>> {
        val leased = CompletableDeferred<SpoolLease>()
        val release = CompletableDeferred<Unit>()
        val held = owner.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                lease.awaitComplete()
                leased.complete(lease)
                release.await()
            }
        }
        return Triple(leased.await(), held, release)
    }

    private fun spool(
        directory: File,
        served: ScriptedMediaHost = host,
        budget: SpoolBudget = SpoolBudget(),
        clock: () -> Long = System::currentTimeMillis,
        owner: CoroutineScope = scope,
        observer: SpoolLockObserver = SpoolLockObserver.None,
    ) = MediaSpool(
        directory,
        served.client,
        budget = budget,
        clock = clock,
        scope = owner,
        stallMs = STALL_MS,
        admission = MediaAdmission(),
        drainMs = DRAIN_MS,
        observer = observer,
    )

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private class SteppedClock {
        private val ahead = AtomicLong()
        private val armed = AtomicBoolean(false)
        val observer = SpoolLockObserver { site, _, _ -> if (site == SpoolLockSite.FENCE && armed.compareAndSet(true, false)) ahead.set(0) }

        fun now(): Long = System.currentTimeMillis() + ahead.get()

        fun expireUntilTheNextFence() {
            ahead.set(PAST_MAX_AGE_MS)
            armed.set(true)
        }

        fun movedBack(): Boolean = !armed.get() && ahead.get() == 0L
    }

    private companion object {
        const val SMALL = 4_000
        const val STALL_MS = 10_000L
        const val DRAIN_MS = 100L
        const val TIMEOUT_MS = 30_000L
        const val EARLIER_RUN_MS = 60_000L
        const val PAST_MAX_AGE_MS = 25 * 60 * 60_000L
    }
}
