package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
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

class MediaSpoolDrainKeepTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a finished download whose driver outlives the drain limit stays the key's entry, untouched by that driver, until a rejection of it (ADR 0236, 0237)`() =
        spoolTest {
            val good = gif(MIB, seed = 1)
            val late = gif(MIB, seed = 2)
            val repaired = gif(MIB, seed = 3)
            val host = rangeStuckPastCompletion(good, late)
            val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1, stepLeaseMs = LONG_MS)
            val directory = temporary.newFolder()
            val spool = spool(directory, host, admission)
            try {
                val (entry, transferId, driver) = spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    until { host.heldBodies.get() > 0 }
                    lease.awaitComplete()
                    Triple(lease.entry, lease.view.transferId, checkNotNull(lease.entry.transfer))
                }
                assertFalse("the drain gave up on a driver that was still running", driver.isCompleted)
                assertSame("the finished entry stayed the key's entry", entry, spool.audit().entries[request.key])
                assertTrue("the abandoned turns came back", admission.idle)
                val sent = host.requests.size
                val kept = entry.state.value

                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    assertEquals(SpoolOrigin.COMPLETE, lease.origin)
                    assertSame(entry, lease.entry)
                    assertEquals(transferId, lease.view.transferId)
                    assertArrayEquals(good, lease.awaitComplete().readBytes())
                    host.release()
                    driver.join()
                }

                assertEquals("the reopen sent nothing", sent, host.requests.size)
                assertEquals(kept.outcome, entry.state.value.outcome)
                assertEquals(kept.completed, entry.state.value.completed)
                assertEquals(transferId, entry.state.value.transferId)
                assertEquals("the late bytes reached no file", listOf(entry.final.name), directory.list().orEmpty().toList())
                assertArrayEquals(good, entry.final.readBytes())
                assertExactlyOneSpeculativeTurn(admission)

                entry.reject(transferId)
                spool.discard(entry, transferId)
                assertNull(spool.audit().entries[request.key])
                host.bytes = repaired
                host.holdRanges = false
                host.throttleRange = { false }
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    assertEquals(SpoolOrigin.STARTED, lease.origin)
                    assertArrayEquals(repaired, lease.awaitComplete().readBytes())
                }
            } finally {
                host.release()
            }
        }

    @Test
    fun `a rejection that arrives while the drain is waiting discards the finished entry the drain keeps (ADR 0237)`() = spoolTest {
        val repaired = gif(MIB, seed = 3)
        val host = rangeStuckPastCompletion(gif(MIB, seed = 1), gif(MIB, seed = 2))
        val paused = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val requested = CompletableDeferred<Unit>()
        val retiredByDiscard = CompletableDeferred<Pair<SpoolEntry?, Boolean>>()
        lateinit var spool: MediaSpool
        spool = spool(temporary.newFolder(), host, MediaAdmission()) { site, _, _ ->
            if (site == SpoolLockSite.DISCARD) requested.complete(Unit)
            if (site == SpoolLockSite.DRAIN) {
                paused.complete(Unit)
                resume.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            val audit = if (site == SpoolLockSite.FENCE) spool.audit() else null
            if (audit?.ops?.get(request.key) == "DISCARD") {
                val held = audit.opEntries[request.key]
                retiredByDiscard.complete(held to (held?.final?.isFile == true))
            }
        }
        try {
            val completed = CompletableDeferred<Pair<SpoolEntry, Long>>()
            val reader = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    until { host.heldBodies.get() > 0 }
                    lease.awaitComplete()
                    completed.complete(lease.entry to lease.view.transferId)
                }
            }
            val (entry, transferId) = completed.await()
            paused.await()
            entry.reject(transferId)
            val discard = scope.async { spool.discard(entry, transferId) }
            requested.await()
            assertNull("the discard waits for the drain that holds its entry", withTimeoutOrNull(QUIET_MS) { discard.await() })
            resume.countDown()
            discard.await()
            reader.await()

            assertTrue("the drain left the entry to the discard", retiredByDiscard.isCompleted)
            assertEquals("the discard took the entry with its file still there", entry to true, retiredByDiscard.await())
            assertNull(spool.audit().entries[request.key])
            assertFalse("the discard deleted the kept file", entry.final.exists())
            host.bytes = repaired
            host.holdRanges = false
            host.throttleRange = { false }
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                assertEquals(SpoolOrigin.STARTED, lease.origin)
                assertArrayEquals(repaired, lease.awaitComplete().readBytes())
            }
        } finally {
            resume.countDown()
            host.release()
        }
    }

    @Test
    fun `a finished download still being published when the drain gives up is attached to, not downloaded again (ADR 0236, 0237)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes, acceptsRanges = false, declaresLength = false).apply { holdWholeAfter = bytes.size.toLong() }
        val spool = spool(temporary.newFolder(), host, MediaAdmission())
        val published = CountDownLatch(1)
        var monitor: Thread? = null
        try {
            val first = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    until { lease.view.contiguousPrefix == bytes.size.toLong() && host.heldBodies.get() > 0 }
                    val held = CountDownLatch(1)
                    monitor = thread {
                        lease.entry.withMonitorForTest {
                            held.countDown()
                            published.await(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                        }
                    }
                    held.await()
                    host.release()
                    until { lease.view.outcome == SpoolOutcome.Complete }
                    lease.entry to checkNotNull(lease.entry.transfer)
                }
            }
            val closed = withTimeoutOrNull(BLOCKED_MS) { first.await() }
            val (entry, driver) = requireNotNull(closed) { "the last close waited for the held publication" }
            assertFalse("the drain gave up during the publication", driver.isCompleted)
            assertNull(entry.finalFile.value)
            assertSame(entry, spool.audit().entries[request.key])

            val attached = CompletableDeferred<SpoolEntry>()
            val reader = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    attached.complete(lease.entry)
                    lease.awaitComplete().readBytes()
                }
            }
            assertSame("the open attached while the publication was held", entry, withTimeoutOrNull(BLOCKED_MS) { attached.await() })
            published.countDown()

            assertArrayEquals(bytes, reader.await())
            assertEquals(1, host.requests.size)
        } finally {
            published.countDown()
            host.release()
            monitor?.join()
        }
    }

    private fun rangeStuckPastCompletion(whole: ByteArray, stuckRange: ByteArray) =
        ScriptedMediaHost(whole, bytesPerSecond = PACED_BYTES_PER_S).apply {
            holdRanges = true
            ignoresCancel = true
            throttleRange = { index -> index > 0 }
            onRequest = { _, range ->
                if (range == 0) bytes = stuckRange
                while (range > 0 && heldBodies.get() == 0) Thread.sleep(POLL_MS)
            }
        }

    private suspend fun assertExactlyOneSpeculativeTurn(admission: MediaAdmission) {
        val release = CompletableDeferred<Unit>()
        val granted = List(2) { CompletableDeferred<Unit>() }
        val probes: List<Job> = granted.map { turn ->
            val transfer = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            scope.launch(start = CoroutineStart.UNDISPATCHED) { transfer.withTurn { turn.complete(Unit); release.await() } }
        }
        granted[0].await()
        delay(QUIET_MS)
        assertFalse("a second speculative turn was free", granted[1].isCompleted)
        release.complete(Unit)
        probes.forEach { it.join() }
    }

    private fun spool(
        directory: File,
        host: ScriptedMediaHost,
        admission: MediaAdmission,
        observer: SpoolLockObserver = SpoolLockObserver.None,
    ) = MediaSpool(
        directory,
        host.client,
        scope = scope,
        stallMs = LONG_MS,
        admission = admission,
        drainMs = DRAIN_MS,
        observer = observer,
    )

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val SMALL = 4_000
        const val MIB = 1024 * 1024
        const val LONG_MS = 10_000L
        const val DRAIN_MS = 100L
        const val BLOCKED_MS = 5_000L
        const val QUIET_MS = 100L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        const val PACED_BYTES_PER_S = 4L * 1024 * 1024
    }
}
