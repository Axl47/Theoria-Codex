package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolRetentionTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val other = SpoolRequest("$URL?other", emptyMap())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `closing one of two leases runs retention, so a file the page stopped protecting is evicted while the other lease stays open (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1))
        spool.markCurrent(listOf(request.key))
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        spool.open(other, AdmissionRole.ACTIVE) { outer ->
            outer.awaitComplete()
            spool.open(other, AdmissionRole.ACTIVE) {
                outer.entry.transfer?.join()
                spool.awaitQuiescent()
                spool.markCurrent(listOf(other.key))
                spool.awaitQuiescent()
                assertNotNull("the formerly current file was already evicted", spool.keptFile(request.key))
            }
            spool.awaitQuiescent()
            assertNull("closing one of two leases left the spool over budget", spool.keptFile(request.key))
            assertEquals(1, outer.entry.leases.value.size)
        }
    }

    @Test
    fun `a new download with no bytes yet evicts no cached file, and a cancel before its first response leaves it cached (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1))
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        spool.awaitQuiescent()
        val requested = CountDownLatch(1)
        val gate = CountDownLatch(1)
        host.onRequest = { _, _ -> requested.countDown(); gate.await() }
        val opening = scope.launch { spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() } }
        try {
            requested.await()
            until { spool.audit().retentionIdle && spool.audit().ops.keys.isEmpty() }
            assertEquals("the new download's lease was attached", 1, spool.audit().entries[other.key]?.leases?.value?.size)
            assertNotNull("a download with no bytes yet evicted the cached file", spool.keptFile(request.key))
            opening.cancel()
            opening.join()
            spool.awaitQuiescent()
            assertNull("the cancelled download left an entry", spool.audit().entries[other.key])
            assertNotNull("the cancelled download left the cached file evicted", spool.keptFile(request.key))
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `a drain that drops its entry and hands a queued reopen to a new seed still runs retention for other keys (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1), drainMs = HANDOFF_DRAIN_MS)
        val third = SpoolRequest("$URL?third", emptyMap())
        spool.markCurrent(listOf(request.key, other.key))
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry.transfer?.join() }
        spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry.transfer?.join() }
        spool.awaitQuiescent()
        spool.markCurrent(listOf(other.key))
        val requested = CountDownLatch(1)
        val gate = CountDownLatch(1)
        host.onRequest = { asked, _ -> if (asked.url.toString().endsWith("third")) { requested.countDown(); gate.await() } }
        val seeding = CountDownLatch(1)
        val releaseSeed = CountDownLatch(1)
        try {
            val first = scope.async { spool.open(third, AdmissionRole.ACTIVE) { requested.await() } }
            until { requested.count == 0L && third.key in spool.audit().ops.keys }
            val reopen = scope.async {
                spool.open(third, AdmissionRole.ACTIVE, seed = { seeding.countDown(); releaseSeed.await(); false }) { }
            }
            until { (spool.audit().waiters[third.key] ?: 0) == 1 }
            assertNotNull("the file the page stopped protecting was evicted before the drain ended", spool.keptFile(request.key))
            first.await()
            seeding.await()
            withTimeout(OTHER_KEY_MS) { until { spool.keptFile(request.key) == null } }
            assertTrue("the successor was still seeding", third.key in spool.audit().ops.keys)
            reopen.cancel()
        } finally {
            releaseSeed.countDown()
            gate.countDown()
        }
    }

    @Test
    fun `a clear that finds a key purging returns only after that purge ends (ADR 0108, 0236)`() = spoolTest {
        val armed = AtomicBoolean(false)
        val paused = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val observer = SpoolLockObserver { site, _, _ ->
            if (site == SpoolLockSite.FENCE && armed.compareAndSet(true, false)) {
                paused.complete(Unit)
                resume.await()
            }
        }
        val spool = spool(ScriptedMediaHost(gif(SMALL)), budget = SpoolBudget(), observer = observer)
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        until { spool.audit().ops.isEmpty() }
        armed.set(true)
        val first = async { spool.clear() }
        try {
            paused.await()
            assertEquals("the first clear's purge holds the key", "PURGE", spool.audit().ops[request.key])
            val second = async { spool.clear() }
            delay(QUIET_MS)
            assertFalse("the second clear returned while the purge it found was still running", second.isCompleted)
            resume.countDown()
            second.await()
            assertNull(spool.keptFile(request.key))
            first.await()
        } finally {
            resume.countDown()
        }
    }

    private fun spool(host: ScriptedMediaHost, budget: SpoolBudget, drainMs: Long = SHORT_DRAIN_MS, observer: SpoolLockObserver = SpoolLockObserver.None) =
        MediaSpool(
            temporary.newFolder(), host.client, budget = budget, scope = scope, stallMs = STALL_MS, admission = MediaAdmission(), drainMs = drainMs, observer = observer,
        )

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val SMALL = 4_000
        const val STALL_MS = 10_000L
        const val SHORT_DRAIN_MS = 100L
        const val HANDOFF_DRAIN_MS = 1_000L
        const val OTHER_KEY_MS = 3_000L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        const val QUIET_MS = 300L
    }
}
