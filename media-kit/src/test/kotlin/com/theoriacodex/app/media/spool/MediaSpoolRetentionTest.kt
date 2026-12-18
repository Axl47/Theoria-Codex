package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
    fun `a download stopped by its last reader runs no retention when it ends after the spool went quiet (ADR 0236, 0308)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL)).apply {
            holdWholeAfter = 1
            ignoresCancel = true
        }
        val passes = AtomicInteger()
        val spool = spool(host, budget = SpoolBudget(), observer = { site, _, _ -> if (site == SpoolLockSite.RETAIN) passes.incrementAndGet() })
        val driver = CompletableDeferred<Job>()
        spool.open(request, AdmissionRole.ACTIVE) { lease ->
            until { host.heldBodies.get() == 1 }
            driver.complete(checkNotNull(lease.entry.transfer))
        }
        spool.awaitQuiescent()
        val quiet = passes.get()
        assertFalse("the stopped download ended before the spool went quiet", driver.await().isCompleted)
        host.release()
        driver.await().join()
        spool.awaitQuiescent()
        assertEquals("the stopped download ran retention after the spool went quiet", quiet, passes.get())
    }

    @Test
    fun `a last close that drops its entry still runs retention for other keys (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1))
        val third = SpoolRequest("$URL?third", emptyMap())
        spool.markCurrent(listOf(request.key, other.key))
        spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry.transfer?.join() }
        spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry.transfer?.join() }
        spool.awaitQuiescent()
        spool.markCurrent(listOf(other.key))
        assertNotNull("nothing ran retention since the page stopped protecting the file", spool.keptFile(request.key))
        val answer = CountDownLatch(1)
        host.onRequest = { _, _ -> answer.await() }
        try {
            spool.open(third, AdmissionRole.ACTIVE) { until { host.requests.size == 3 } }
            withTimeout(OTHER_KEY_MS) { until { spool.keptFile(request.key) == null } }
        } finally {
            answer.countDown()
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

    @Test
    fun `a finished download lists the directory for its stale parts before it publishes, so none of its listings follow a reader seeing it complete (ADR 0233, 0236)`() = spoolTest {
        val leased = CountDownLatch(1)
        val entry = AtomicReference<SpoolEntry?>()
        val publishedWhenListed = Collections.synchronizedList(mutableListOf<Boolean>())
        val directory = object : File(temporary.newFolder().path) {
            override fun listFiles(): Array<File>? = super.listFiles().also {
                entry.get()?.takeIf(Thread::holdsLock)?.let { held -> publishedWhenListed += held.finalFile.value != null }
            }
        }
        val host = ScriptedMediaHost(gif(SMALL)).apply { onRequest = { _, _ -> leased.await(TIMEOUT_MS, TimeUnit.MILLISECONDS) } }
        spool(host, budget = SpoolBudget(), directory = directory).open(request, AdmissionRole.ACTIVE) { lease ->
            entry.set(lease.entry)
            leased.countDown()
            lease.awaitComplete()
        }

        assertEquals(listOf(false), publishedWhenListed.toList())
    }

    @Test
    fun `a clear of idle keys lists the directory once and still deletes every plain, generation and part file (ADR 0236)`() = spoolTest {
        val listings = AtomicInteger()
        val directory = object : File(temporary.newFolder().path) {
            override fun listFiles(): Array<File>? = super.listFiles().also { listings.incrementAndGet() }
        }
        val spool = spool(ScriptedMediaHost(gif(SMALL)), budget = SpoolBudget(), directory = directory)
        val keys = (1..IDLE_KEYS).map { index ->
            SpoolRequest("$URL?idle$index", emptyMap()).also { idle -> spool.open(idle, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() } }.key
        }
        spool.awaitQuiescent()
        val earlierRun = "f".repeat(keys.first().length)
        (keys + earlierRun).forEach { key ->
            listOf(key, "$key.7.final", "$key.7.3.part").forEach { name -> File(directory, name).writeBytes(gif(SMALL)) }
        }
        listings.set(0)
        spool.clear()
        spool.awaitQuiescent()
        assertEquals("a clear of idle keys listed the directory more than once", 1, listings.get())
        assertEquals(emptyList<String>(), File(directory.path).list().orEmpty().toList())
    }

    @Test
    fun `a clear that is a fresh spool's first operation lists the directory once and deletes an earlier run's files (ADR 0236)`() = spoolTest {
        val listings = AtomicInteger()
        val directory = object : File(temporary.newFolder().path) {
            override fun listFiles(): Array<File>? = super.listFiles().also { listings.incrementAndGet() }
        }
        listOf(request.key, "${request.key}.7.final", "${request.key}.7.3.part").forEach { name -> File(directory, name).writeBytes(gif(SMALL)) }
        val spool = spool(ScriptedMediaHost(gif(SMALL)), budget = SpoolBudget(), directory = directory)
        listings.set(0)
        spool.clear()
        spool.awaitQuiescent()
        assertEquals("a cold clear listed the directory more than once", 1, listings.get())
        assertEquals(emptyList<String>(), File(directory.path).list().orEmpty().toList())
    }

    @Test
    fun `a clear deletes the files that appear after its listing in a key that was busy then (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val listed = CompletableDeferred<Unit>()
        val spool = spool(ScriptedMediaHost(bytes), budget = SpoolBudget(), observer = { site, _, _ -> if (site == SpoolLockSite.CLEAR) listed.complete(Unit) })
        val copying = CountDownLatch(1)
        val finishSeed = CountDownLatch(1)
        val seeding = scope.launch {
            spool.open(request, AdmissionRole.ACTIVE, seed = { file -> copying.countDown(); finishSeed.await(); file.writeBytes(bytes); true }) { }
        }
        val late = File(spool.directory, "${request.key}.1.1.part")
        try {
            copying.await()
            assertTrue("a key preparing its first file is known to the spool", request.key in spool.knownKeys())
            seeding.cancel()
            seeding.join()
            val clearing = async { spool.clear() }
            listed.await()
            assertEquals("the key is busy in PREPARE when clear lists the directory", "PREPARE", spool.audit().ops[request.key])
            late.writeBytes(bytes)
            finishSeed.countDown()
            clearing.await()
        } finally {
            finishSeed.countDown()
        }
        spool.awaitQuiescent()
        assertFalse("a part file written after the listing survived the clear", late.exists())
        assertNull("the seed that landed after the listing survived the clear", spool.keptFile(request.key))
    }

    private fun spool(
        host: ScriptedMediaHost,
        budget: SpoolBudget,
        drainMs: Long = SHORT_DRAIN_MS,
        observer: SpoolLockObserver = SpoolLockObserver.None,
        directory: File = temporary.newFolder(),
    ) =
        MediaSpool(
            directory, host.client, budget = budget, scope = scope, stallMs = STALL_MS, admission = MediaAdmission(), drainMs = drainMs, observer = observer,
        )

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val SMALL = 4_000
        const val STALL_MS = 10_000L
        const val SHORT_DRAIN_MS = 100L
        const val OTHER_KEY_MS = 3_000L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        const val QUIET_MS = 300L
        const val IDLE_KEYS = 4
    }
}
