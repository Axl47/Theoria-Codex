package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolRejectTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val broken = gif(SMALL, seed = 1)
    private val repaired = gif(SMALL, seed = 2)

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `an open after a rejection downloads the file again before any discard is requested, and the late discard then changes nothing (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val spool = spool(host)
        val (entry, transferId) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry to lease.view.transferId }
        host.bytes = repaired

        entry.reject(transferId)
        val (origin, bytes) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }
        spool.discard(entry, transferId)

        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
        assertNotSame(entry, spool.audit().entries[request.key])
        assertArrayEquals(repaired, spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete().readBytes() })
        assertEquals(2, host.wholeRequests)
    }

    @Test
    fun `a rejection naming another transfer changes nothing, and a stale one never undoes the current one (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val spool = spool(host)
        val (entry, transferId) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry to lease.view.transferId }
        host.bytes = repaired

        entry.reject(transferId + 1)
        assertEquals(SpoolOrigin.COMPLETE, spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin })

        val restarting = ScriptedMediaHost(gif(MIB))
        val fresh = spool(restarting, temporary.newFolder())
        val (other, earlier, current) = fresh.completeAfterRestart(restarting, request, broken)
        other.reject(earlier)
        assertEquals(SpoolOrigin.COMPLETE, fresh.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin })
        restarting.bytes = repaired
        other.reject(current)
        other.reject(earlier)
        val (origin, bytes) = fresh.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }
        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
    }

    @Test
    fun `a drain that drops its entry while a worker is publishing it still deletes the published file, so the next open downloads again (ADR 0236, 0237)`() =
        spoolTest {
            val host = ScriptedMediaHost(gif(MIB)).apply {
                holdWholeAfter = HELD_BYTES
                holdRanges = true
                ignoresCancel = true
            }
            val stopped = CompletableDeferred<Unit>()
            val observer = SpoolLockObserver { site, _, _ -> if (site == SpoolLockSite.DRAIN) stopped.complete(Unit) }
            val spool = spool(host, observer = observer)
            val holding = CountDownLatch(1)
            val publishing = CountDownLatch(1)
            lateinit var worker: Thread
            val first = async {
                spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                    while (host.heldBodies.get() == 0) delay(POLL_MS)
                    val entry = lease.entry
                    worker = thread {
                        entry.withMonitorForTest {
                            holding.countDown()
                            publishing.await()
                            entry.final.writeBytes(broken)
                            entry.publish(entry.update { SpoolState.complete(broken.size.toLong(), it.policy) }.transferId)
                        }
                    }
                    holding.await()
                    entry to lease.view.transferId
                }
            }
            try {
                stopped.await()
                while (blockedCount(worker) == 0) delay(POLL_MS)
                publishing.countDown()
                val (entry, _) = first.await()
                assertFalse("the drop deleted the file the worker published", entry.final.exists())
                host.bytes = repaired

                val (origin, bytes) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() }

                assertEquals(SpoolOrigin.STARTED, origin)
                assertArrayEquals(repaired, bytes)
            } finally {
                publishing.countDown()
                host.release()
            }
        }

    @Test
    fun `a clear that finds a drain waits for the discard a rejection starts when the drain hands its queued open over (ADR 0108, 0237)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB)).apply {
            holdWholeAfter = HELD_BYTES
            holdRanges = true
            ignoresCancel = true
        }
        val cleared = CompletableDeferred<Unit>()
        val armed = AtomicBoolean(false)
        val paused = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.CLEAR) cleared.complete(Unit)
            if (site == SpoolLockSite.FENCE && armed.compareAndSet(true, false)) {
                paused.complete(Unit)
                resume.await()
            }
        }
        val spool = spool(host, observer = observer, drainMs = LONG_DRAIN_MS)
        val opened = CompletableDeferred<Pair<SpoolEntry, Long>>()
        val first = async {
            spool.open(request, AdmissionRole.VISIBLE_CARD) { lease ->
                while (host.heldBodies.get() == 0) delay(POLL_MS)
                opened.complete(lease.entry to lease.view.transferId)
            }
        }
        val (entry, transferId) = opened.await()
        try {
            while (spool.audit().ops[request.key] != "DRAIN") delay(POLL_MS)
            entry.reject(transferId)
            val reopened = async { spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin } }
            while (spool.audit().waiters[request.key] != 1) delay(POLL_MS)
            armed.set(true)
            val clear = async { spool.clear() }
            cleared.await()
            host.release()
            paused.await()
            assertEquals("the queued open handed the key to the rejected entry's discard", "DISCARD", spool.audit().ops[request.key])
            delay(SHORT_DRAIN_MS * 3)
            assertFalse("clear returned while the discard still owned the rejected file", clear.isCompleted)
            resume.countDown()
            clear.await()
            assertEquals(SpoolOrigin.STARTED, reopened.await())
            first.await()
        } finally {
            resume.countDown()
            host.release()
        }
    }

    @Test
    fun `a discard that arrives while the discard of the same entry is deleting its file waits until the file is gone (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val armed = AtomicBoolean(false)
        val fences = AtomicInteger()
        val paused = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.FENCE && armed.get() && fences.incrementAndGet() == 2) {
                paused.complete(Unit)
                resume.await()
            }
        }
        val spool = spool(host, observer = observer)
        val (entry, transferId) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry to lease.view.transferId }
        armed.set(true)
        val first = async { spool.discard(entry, transferId) }
        try {
            paused.await()
            assertNull("the first discard took the entry out of the map before deleting its file", spool.audit().entries[request.key])
            assertTrue(entry.final.isFile)
            val second = async { spool.discard(entry, transferId) }
            delay(SHORT_DRAIN_MS * 3)
            assertFalse("the second discard returned while the file was still on disk", second.isCompleted)
            resume.countDown()
            second.await()
            assertFalse(entry.final.exists())
            first.await()
        } finally {
            resume.countDown()
        }
    }

    @Test
    fun `a clear waits for a discard that already owned its file when the clear took its snapshot (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val armed = AtomicBoolean(false)
        val fences = AtomicInteger()
        val paused = CompletableDeferred<Unit>()
        val cleared = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.CLEAR) cleared.complete(Unit)
            if (site == SpoolLockSite.FENCE && armed.get() && fences.incrementAndGet() == 2) {
                paused.complete(Unit)
                resume.await()
            }
        }
        val spool = spool(host, observer = observer)
        val (entry, transferId) = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry to lease.view.transferId }
        armed.set(true)
        val discard = async { spool.discard(entry, transferId) }
        try {
            paused.await()
            assertEquals("DISCARD", spool.audit().ops[request.key])
            assertTrue(entry.final.isFile)
            val clear = async { spool.clear() }
            cleared.await()
            delay(SHORT_DRAIN_MS * 3)
            assertFalse("clear returned while a discard it found at its snapshot still owned the file", clear.isCompleted)
            resume.countDown()
            clear.await()
            assertFalse(entry.final.exists())
            discard.await()
        } finally {
            resume.countDown()
        }
    }

    @Test
    fun `an open that arrives on a rejected entry a reader still holds after a clear starts its discard after that clear, and the burial waits for the reader (ADR 0237)`() = spoolTest {
        val host = ScriptedMediaHost(broken)
        val spool = spool(host)
        val opened = CompletableDeferred<Triple<SpoolEntry, Long, File>>()
        val detach = CompletableDeferred<Unit>()
        val reader = async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                opened.complete(Triple(lease.entry, lease.view.transferId, lease.awaitComplete()))
                detach.await()
            }
        }
        val (entry, transferId, file) = opened.await()
        entry.reject(transferId)
        host.bytes = repaired
        host.holdWholeAfter = 0

        spool.clear()

        assertEquals("clear kept the entry its reader holds and started nothing", emptyMap<String, String>(), spool.audit().ops)
        assertTrue(file.isFile)
        val late = async { spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() } }
        while (host.heldBodies.get() == 0) delay(POLL_MS)
        assertEquals(1, spool.audit().doomed)
        assertArrayEquals("the reader keeps its file while the late discard is behind it", broken, file.readBytes())

        detach.complete(Unit)
        reader.await()
        while (spool.audit().doomed != 0) delay(POLL_MS)
        assertFalse(file.exists())
        host.release()
        val (origin, bytes) = late.await()
        assertEquals(SpoolOrigin.STARTED, origin)
        assertArrayEquals(repaired, bytes)
    }

    private fun blockedCount(holder: Thread): Int =
        ManagementFactory.getThreadMXBean().dumpAllThreads(true, false).count { info ->
            info.threadState == Thread.State.BLOCKED && info.lockOwnerId == holder.id
        }

    private fun spool(
        host: ScriptedMediaHost,
        directory: File = temporary.newFolder(),
        observer: SpoolLockObserver = SpoolLockObserver.None,
        drainMs: Long = SHORT_DRAIN_MS,
    ) = MediaSpool(directory, host.client, scope = scope, stallMs = STALL_MS, admission = MediaAdmission(), drainMs = drainMs, observer = observer)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private companion object {
        const val SMALL = 4_000
        const val MIB = 1024 * 1024
        const val STALL_MS = 10_000L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        const val HELD_BYTES = 64L * 1024
        const val SHORT_DRAIN_MS = 100L
        const val LONG_DRAIN_MS = 60_000L
    }
}
