package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.io.IOException
import java.lang.management.ManagementFactory
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolLockScopeTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val other = SpoolRequest("$URL?other", emptyMap())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a drain that waits on one key's driver does not delay opening another key (ADR 0236)`() = spoolTest {
        whileOneKeyDrains { spool, host ->
            host.holdWholeAfter = Long.MAX_VALUE
            withTimeout(OTHER_KEY_MS) {
                spool.open(other, AdmissionRole.ACTIVE) { lease -> assertArrayEquals(host.bytes, lease.awaitComplete().readBytes()) }
            }
        }
    }

    @Test
    fun `a clear cancelled while it waits for a draining key ends at once (ADR 0236)`() = spoolTest {
        val snapshot = CompletableDeferred<Unit>()
        whileOneKeyDrains(observer = { site, _, _ -> if (site == SpoolLockSite.CLEAR) snapshot.complete(Unit) }) { spool, _ ->
            val clearing = scope.launch { spool.clear() }
            snapshot.await()
            delay(QUIET_MS)
            clearing.cancel()
            withTimeout(OTHER_KEY_MS) { clearing.join() }
        }
    }

    @Test
    fun `a clear cancelled once it holds its first key still sweeps every other key (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host)
        val fenced = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry }
        spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(fenced) { entered.countDown(); release.await() } }
        entered.await()
        val clearing = try {
            val clearing = scope.launch { spool.clear() }
            until { blockedOn(holder) }
            clearing.cancel()
            clearing
        } finally {
            release.countDown()
        }
        withTimeout(OTHER_KEY_MS) { clearing.join() }
        until { spool.busyKeys().isEmpty() }
        assertNull("the first key was purged", spool.keptFile(request.key))
        assertNull("the clear went on to the other key after its cancellation", spool.keptFile(other.key))
    }

    @Test
    fun `an eviction while another key drains does not count that key's entry, so it keeps the files the budget fits (ADR 0236)`() = spoolTest {
        val older = SpoolRequest("$URL?older", emptyMap())
        val close = CompletableDeferred<Unit>()
        var newer: Job? = null
        whileOneKeyDrains(
            SpoolBudget(maxFiles = 2),
            before = { spool, _ ->
                spool.markCurrent(listOf(older.key, other.key))
                spool.open(older, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
                val complete = CompletableDeferred<Unit>()
                newer = scope.launch { spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); complete.complete(Unit); close.await() } }
                complete.await()
            },
        ) { spool, _ ->
            spool.markCurrent(emptyList())
            assertTrue("the draining key still holds its lock during the pass", request.key in spool.busyKeys())
            close.complete(Unit)
            withTimeout(OTHER_KEY_MS) { checkNotNull(newer).join() }
            until { spool.busyKeys() == setOf(request.key) }
            assertNotNull("two files fit the budget, so the older one stays", spool.keptFile(older.key))
            assertNotNull(spool.keptFile(other.key))
        }
    }

    private suspend fun whileOneKeyDrains(
        budget: SpoolBudget = SpoolBudget(),
        observer: SpoolLockObserver = SpoolLockObserver.None,
        before: suspend (MediaSpool, ScriptedMediaHost) -> Unit = { _, _ -> },
        check: suspend (MediaSpool, ScriptedMediaHost) -> Unit,
    ) {
        val host = ScriptedMediaHost(gif(MIB), acceptsRanges = false).apply { ignoresCancel = true }
        val spool = spool(host, budget = budget, drainMs = LONG_DRAIN_MS, observer = observer)
        before(spool, host)
        host.holdWholeAfter = HELD
        val driver = CompletableDeferred<Pair<SpoolEntry, Job>>()
        val first = scope.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { host.heldBodies.get() > 0 }
                driver.complete(lease.entry to checkNotNull(lease.entry.transfer))
            }
        }
        try {
            val (entry, job) = driver.await()
            until { entry.transfer == null }
            check(spool, host)
            assertTrue("the first key's drain was still waiting", !job.isCompleted && first.isActive)
        } finally {
            host.release()
        }
        first.await()
    }

    @Test
    fun `a seed copy still running for one key does not delay opening another key (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host)
        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val seeded = scope.async {
            spool.open(request, AdmissionRole.VISIBLE_CARD, seed = { copying.countDown(); finish.await(); false }) { lease -> lease.awaitComplete().length() }
        }
        try {
            copying.await()
            withTimeout(OTHER_KEY_MS) {
                spool.open(other, AdmissionRole.VISIBLE_CARD) { lease -> assertArrayEquals(host.bytes, lease.awaitComplete().readBytes()) }
            }
            assertTrue("the first key's seed was still copying", seeded.isActive && finish.count == 1L)
        } finally {
            finish.countDown()
        }
        assertEquals(SMALL.toLong(), seeded.await())
    }

    @Test
    fun `two opens of one key that arrive while it seeds share one entry and one seed (ADR 0233, 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val asks = KeyAsks()
        val spool = spool(host, observer = asks)
        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val seeds = AtomicInteger()
        val attached = AtomicInteger()
        val seed = { file: File ->
            seeds.incrementAndGet()
            copying.countDown()
            finish.await()
            file.writeBytes(bytes)
            true
        }
        val opens = List(2) {
            scope.async {
                spool.open(request, AdmissionRole.VISIBLE_CARD, seed) { lease ->
                    attached.incrementAndGet()
                    lease.awaitComplete()
                    lease.entry
                }
            }
        }
        val released = try {
            copying.await()
            delay(QUIET_MS)
            assertEquals("no open attached while the key was still seeding", 0, attached.get())
            System.nanoTime()
        } finally {
            finish.countDown()
        }
        val (one, two) = opens.map { it.await() }
        assertEquals("both opens asked for the key while it seeded", 2, asks.before(released))
        assertSame(one, two)
        assertEquals(1, seeds.get())
        assertEquals(0, host.requests.size)
    }

    @Test
    fun `two opens of one key that arrive while its driver drains wait for the drain and then share one entry (ADR 0233, 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB), acceptsRanges = false).apply {
            holdWholeAfter = HELD
            ignoresCancel = true
        }
        val asks = KeyAsks()
        val spool = spool(host, drainMs = LONG_DRAIN_MS, observer = asks)
        val driver = CompletableDeferred<Pair<SpoolEntry, Job>>()
        val first = scope.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { host.heldBodies.get() > 0 }
                driver.complete(lease.entry to checkNotNull(lease.entry.transfer))
            }
        }
        val (stopping, job) = driver.await()
        until { stopping.transfer == null }
        host.holdWholeAfter = Long.MAX_VALUE
        val attached = AtomicInteger()
        val reopens = List(2) {
            scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    attached.incrementAndGet()
                    lease.awaitComplete()
                    lease.entry
                }
            }
        }
        val released = try {
            delay(QUIET_MS)
            assertTrue("the drain was still waiting", !job.isCompleted && first.isActive)
            assertEquals("no open attached while the key was still draining", 0, attached.get())
            System.nanoTime()
        } finally {
            host.release()
        }
        first.await()
        val (one, two) = reopens.map { it.await() }
        assertEquals("the first open's attach and detach and both reopens asked for the key while it drained", 4, asks.before(released))
        assertSame(one, two)
        assertSame("the drained entry kept its bytes for resume", stopping, one)
    }

    @Test
    fun `a driver abandoned at the drain limit gives back the turns its blocked ranges hold (ADR 0234, 0236)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1, stepLeaseMs = LONG_DRAIN_MS)
        val host = ScriptedMediaHost(gif(MIB), bytesPerSecond = PACED_BYTES_PER_S).apply {
            holdRanges = true
            ignoresCancel = true
        }
        val spool = spool(host, admission = admission, drainMs = SHORT_DRAIN_MS)
        val granted = AtomicLong()
        val closed = AtomicLong()
        val driver = try {
            val waiting = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            var probe: Job? = null
            val driver = spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { host.heldBodies.get() > 0 }
                val entry = lease.entry
                probe = scope.launch {
                    until { entry.leases.value.isEmpty() }
                    closed.set(System.nanoTime())
                    waiting.withTurn { granted.set(System.nanoTime()) }
                }
                checkNotNull(entry.transfer)
            }
            assertTrue("the abandoned driver's ranges were still blocked", !driver.isCompleted && host.heldBodies.get() > 0)
            withTimeout(OTHER_KEY_MS) { checkNotNull(probe).join() }
            assertHeldUntilDrainLimit(closed.get(), granted.get(), SHORT_DRAIN_MS)
            driver
        } finally {
            host.release()
        }
        driver.join()
    }

    @Test
    fun `retiring an entry waits for its writer outside the spool lock, and a reopen of that key waits for the fence (ADR 0233, 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes).apply { status = HTTP_NOT_FOUND }
        val asks = KeyAsks()
        val spool = spool(host, observer = asks)
        val writer = CompletableDeferred<Thread>()
        val release = CountDownLatch(1)
        val failed = scope.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                assertTrue(runCatching { lease.awaitComplete() }.exceptionOrNull() is SpoolFailure.Http)
                val entered = CountDownLatch(1)
                writer.complete(thread { synchronized(lease.entry) { entered.countDown(); release.await() } })
                entered.await()
            }
        }
        val reopened = AtomicInteger()
        val (reopen, released) = try {
            val holder = writer.await()
            until { blockedOn(holder) }
            host.status = null
            val reopen = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease ->
                    reopened.incrementAndGet()
                    lease.awaitComplete().readBytes()
                }
            }
            withTimeout(OTHER_KEY_MS) {
                spool.open(other, AdmissionRole.ACTIVE) { lease -> assertArrayEquals(bytes, lease.awaitComplete().readBytes()) }
            }
            delay(QUIET_MS)
            assertTrue("the retire was still waiting for the writer", failed.isActive && blockedOn(holder))
            assertEquals("the same key's reopen waited for the fence", 0, reopened.get())
            reopen to System.nanoTime()
        } finally {
            release.countDown()
        }
        failed.await()
        assertArrayEquals(bytes, reopen.await())
        assertEquals("both opens of each key and the reopen asked for their key before the fence ended", 5, asks.before(released))
    }

    @Test
    fun `an open cancelled while it seeds cannot leave a later open of the same key on a forgotten admission transfer (ADR 0233, 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val asks = KeyAsks()
        val spool = spool(host, observer = asks)
        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val cancelled = scope.async { spool.open(request, AdmissionRole.ACTIVE, seed = { copying.countDown(); finish.await(); false }) { } }
        val (reopen, released) = try {
            copying.await()
            cancelled.cancel()
            spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            val reopen = scope.async { spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete().readBytes() } }
            delay(QUIET_MS)
            assertTrue("the cancelled open was still seeding", finish.count == 1L && !cancelled.isCompleted)
            reopen to System.nanoTime()
        } finally {
            finish.countDown()
        }
        assertArrayEquals(host.bytes, withTimeout(OTHER_KEY_MS) { reopen.await() })
        assertEquals("the cancelled open, the other key's open and the reopen asked for their keys while the seed ran", 4, asks.before(released))
    }

    @Test
    fun `an eviction does not count a file another eviction is still deleting, so it keeps an entry the budget fits (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1))
        val evicted = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(evicted) { entered.countDown(); release.await() } }
        entered.await()
        val firstPass = try {
            val firstPass = scope.async { spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() } }
            until { blockedOn(holder) }
            spool.markCurrent(listOf(request.key))
            spool.open(other, AdmissionRole.ACTIVE) { lease -> assertEquals(SpoolOrigin.COMPLETE, lease.origin) }
            until { spool.busyKeys() == setOf(request.key) }
            assertTrue("the first eviction was still deleting the other file", blockedOn(holder))
            assertNotNull("the second eviction kept the file the budget fits once the first deletion ends", spool.keptFile(other.key))
            firstPass
        } finally {
            release.countDown()
        }
        firstPass.await()
        until { spool.busyKeys().isEmpty() }
        assertNull(spool.keptFile(request.key))
        assertNotNull(spool.keptFile(other.key))
    }

    @Test
    fun `an eviction purges each victim on its own, so neither the pass that claimed them nor a reopen of one waits for another's retire fence (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1))
        val third = SpoolRequest("$URL?third", emptyMap())
        spool.markCurrent(listOf(request.key, other.key, third.key))
        val fenced = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry }
        spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        spool.open(third, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(fenced) { entered.countDown(); release.await() } }
        entered.await()
        val evicting = try {
            spool.markCurrent(emptyList())
            val evicting = scope.async { spool.open(third, AdmissionRole.ACTIVE) { lease -> assertEquals(SpoolOrigin.COMPLETE, lease.origin) } }
            until { blockedOn(holder) }
            val reopened = withTimeout(OTHER_KEY_MS) { spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.origin to lease.awaitComplete().readBytes() } }
            assertEquals("the other key was evicted with the fenced one", SpoolOrigin.STARTED to host.bytes.toList(), reopened.first to reopened.second.toList())
            withTimeout(OTHER_KEY_MS) { evicting.await() }
            assertTrue("the fenced key's purge was still waiting", blockedOn(holder))
            evicting
        } finally {
            release.countDown()
        }
        evicting.await()
    }

    @Test
    fun `range workers a version restart abandons give back their turns at the drain limit (ADR 0234, 0236)`() = spoolTest {
        abandonedRangesGiveBackTurns { entry -> entry.update { it.fallBack(entry.state.value.claims.first { claim -> !claim.sequential }.id) } }
    }

    @Test
    fun `range workers a range refusal abandons give back their turns at the drain limit while the transfer goes on (ADR 0234, 0236)`() = spoolTest {
        val admission = MediaAdmission(turns = 2, maxSpeculativeInFlight = 2, stepLeaseMs = LONG_DRAIN_MS)
        val host = ScriptedMediaHost(gif(2 * MIB), bytesPerSecond = PACED_BYTES_PER_S).apply {
            holdRanges = true
            ignoresCancel = true
        }
        val spool = spool(host, admission = admission, stallMs = ABANDON_MS)
        try {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                val entry = lease.entry
                until { host.heldBodies.get() > 0 }
                lease.role = AdmissionRole.NEXT_SWIPE
                val outcome = CompletableDeferred<SpoolOutcome?>()
                val granted = AtomicLong()
                val probe = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }.withTurn {
                        granted.set(System.nanoTime())
                        outcome.complete(entry.state.value.outcome)
                    }
                }
                delay(QUIET_MS)
                assertTrue("the live sequential worker and the blocked ranges filled the speculative turns", !outcome.isCompleted)
                val refused = System.nanoTime()
                entry.update { it.refuseRanges(it.claims.first { claim -> !claim.sequential }.id) }
                withTimeout(OTHER_KEY_MS) { probe.join() }
                assertHeldUntilDrainLimit(refused, granted.get(), ABANDON_MS)
                assertEquals("the probe ran while the sequential download was still going", null, outcome.await())
                assertTrue("the abandoned range bodies were still blocked", host.openBodies.get() >= host.heldBodies.get())
            }
        } finally {
            host.release()
        }
    }

    @Test
    fun `range workers still blocked when the transfer ends give back their turns at the drain limit (ADR 0234, 0236)`() = spoolTest {
        abandonedRangesGiveBackTurns { entry -> entry.update { it.lost(SpoolFailure.Transport(IOException("lost"))) } }
    }

    private suspend fun abandonedRangesGiveBackTurns(abandon: (SpoolEntry) -> Unit) {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1, stepLeaseMs = LONG_DRAIN_MS)
        val host = ScriptedMediaHost(gif(MIB), bytesPerSecond = PACED_BYTES_PER_S).apply {
            holdRanges = true
            ignoresCancel = true
        }
        val spool = spool(host, admission = admission, stallMs = ABANDON_MS)
        try {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { host.heldBodies.get() > 0 }
                lease.role = AdmissionRole.NEXT_SWIPE
                val granted = AtomicLong()
                val waiting = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
                val probe = scope.launch(start = CoroutineStart.UNDISPATCHED) { waiting.withTurn { granted.set(System.nanoTime()) } }
                delay(QUIET_MS)
                assertTrue("the blocked ranges filled the speculative turns before the abandonment", !probe.isCompleted)
                val abandoned = System.nanoTime()
                abandon(lease.entry)
                withTimeout(OTHER_KEY_MS) { probe.join() }
                assertHeldUntilDrainLimit(abandoned, granted.get(), ABANDON_MS)
                assertTrue("the abandoned range bodies were still blocked", host.openBodies.get() >= host.heldBodies.get())
            }
        } finally {
            host.release()
        }
    }

    @Test
    fun `an open cancelled while its seed lands still registers and runs retention when the spool lock is busy as it publishes (ADR 0233, 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val holding = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val blockCurrent = AtomicBoolean()
        val directory = temporary.newFolder()
        val spool = MediaSpool(
            directory, host.client, budget = SpoolBudget(maxFiles = 1), scope = scope, stallMs = STALL_MS, admission = MediaAdmission(),
            drainMs = SHORT_DRAIN_MS,
            observer = { site, _, _ -> if (site == SpoolLockSite.CURRENT && blockCurrent.get()) { holding.countDown(); unblock.await() } },
        )
        spool.open(other, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { lease -> assertEquals(SpoolOrigin.COMPLETE, lease.origin) }
        val copying = CountDownLatch(1)
        val land = CountDownLatch(1)
        val seed = { file: File -> copying.countDown(); land.await(); file.writeBytes(bytes); true }
        val cancelled = scope.async { spool.open(request, AdmissionRole.ACTIVE, seed = seed) { } }
        val busy = try {
            copying.await()
            blockCurrent.set(true)
            val busy = scope.async { spool.markCurrent(emptyList()) }
            holding.await()
            cancelled.cancel()
            land.countDown()
            until { File(directory, request.key).isFile }
            delay(QUIET_MS)
            assertTrue("the spool lock was still held after the seed landed", busy.isActive)
            assertTrue("the cancelled open was still waiting to publish", !cancelled.isCompleted)
            busy
        } finally {
            land.countDown()
            unblock.countDown()
        }
        busy.await()
        runCatching { cancelled.await() }
        withTimeout(OTHER_KEY_MS) { until { spool.keptFile(other.key) == null } }
        assertEquals("the cancelled open's seed was published as the key's entry", SpoolOutcome.Complete, spool.tracked()[request.key]?.state?.value?.outcome)
        assertArrayEquals(bytes, spool.keptFile(request.key)?.readBytes())
    }

    @Test
    fun `an eviction does not count a file whose deletion ends while it reads the directory (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL))
        val armed = AtomicBoolean()
        val release = CountDownLatch(1)
        val endDeletionAfterCheck = { file: File, exists: Boolean ->
            if (exists && armed.get() && Thread.currentThread().stackTrace.any { it.methodName == "evictions" } && armed.compareAndSet(true, false)) {
                release.countDown()
                while (file.exists()) Thread.sleep(POLL_MS)
                Thread.sleep(QUIET_MS)
            }
        }
        val directory = object : File(temporary.newFolder().path) {
            override fun listFiles(): Array<File>? = super.listFiles()?.map { child ->
                object : File(child.path) {
                    override fun isFile(): Boolean = super.isFile().also { exists -> if (name == request.key) endDeletionAfterCheck(this, exists) }
                }
            }?.toTypedArray()
        }
        val spool = MediaSpool(directory, host.client, budget = SpoolBudget(maxFiles = 1), scope = scope, stallMs = STALL_MS, admission = MediaAdmission())
        val evicted = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry }
        val entered = CountDownLatch(1)
        val holder = thread { synchronized(evicted) { entered.countDown(); release.await() } }
        entered.await()
        val firstPass = try {
            val firstPass = scope.async { spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() } }
            until { blockedOn(holder) }
            spool.markCurrent(listOf(request.key))
            armed.set(true)
            spool.open(other, AdmissionRole.ACTIVE) { lease -> assertEquals(SpoolOrigin.COMPLETE, lease.origin) }
            assertTrue("the second eviction read the directory while the first deletion ended", !armed.get() && !File(directory, request.key).exists())
            until { spool.busyKeys().isEmpty() }
            assertNotNull("the second eviction kept the only file left once every purge ended", spool.keptFile(other.key))
            firstPass
        } finally {
            release.countDown()
        }
        firstPass.await()
    }

    @Test
    fun `an eviction that skips a victim held by an open runs again when that open leaves without a lease (ADR 0236)`() = skippedWhileHeld(earlierRun = false)

    @Test
    fun `an eviction that leaves out an earlier run's file held by an open counts it when that open leaves without a lease (ADR 0236)`() =
        skippedWhileHeld(earlierRun = true)

    private fun skippedWhileHeld(earlierRun: Boolean) = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val directory = temporary.newFolder()
        val armed = AtomicBoolean()
        val detaches = AtomicInteger()
        val holding = CountDownLatch(1)
        val unhold = CountDownLatch(1)
        val deciding = CountDownLatch(1)
        val decided = CountDownLatch(1)
        val spoolRef = CompletableDeferred<MediaSpool>()
        val observer = SpoolLockObserver { site, _, _ ->
            if (!armed.get()) return@SpoolLockObserver
            when (site) {
                SpoolLockSite.CURRENT -> { holding.countDown(); unhold.await() }
                SpoolLockSite.DETACH -> if (detaches.incrementAndGet() == 1) {
                    scope.launch { spoolRef.await().markCurrent(emptyList()) }
                    Thread.sleep(QUIET_MS)
                }
                SpoolLockSite.RETAIN -> if (deciding.count > 0) { deciding.countDown(); decided.await() }
                else -> Unit
            }
        }
        val seed = { file: File -> file.writeBytes(bytes); true }
        if (earlierRun) File(directory, request.key).apply { writeBytes(bytes); setLastModified(System.currentTimeMillis() - EARLIER_RUN_MS) }
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1), observer = observer, directory = directory).also(spoolRef::complete)
        if (!earlierRun) spool.open(request, AdmissionRole.ACTIVE, seed = seed) { }
        val close = CompletableDeferred<Unit>()
        val newer = scope.async { spool.open(other, AdmissionRole.ACTIVE, seed = seed) { close.await() } }
        until { spool.keptFile(other.key) != null }
        assertTrue("both files are on disk before the eviction", File(directory, request.key).isFile)
        armed.set(true)
        try {
            close.complete(Unit)
            until { holding.count == 0L }
            until { other.key !in spool.busyKeys() }
            delay(QUIET_MS)
            val reopen = scope.async { spool.open(request, AdmissionRole.ACTIVE) { } }
            until { request.key in spool.busyKeys() }
            unhold.countDown()
            until { deciding.count == 0L }
            assertTrue("the reopen still holds its key, so the eviction could not claim it", request.key in spool.busyKeys() && reopen.isActive)
            reopen.cancel()
            until { request.key !in spool.busyKeys() }
            assertTrue("the eviction left the file while the reopen held its key", File(directory, request.key).isFile)
        } finally {
            unhold.countDown()
            decided.countDown()
        }
        newer.await()
        withTimeout(OTHER_KEY_MS) { until { !File(directory, request.key).exists() } }
        assertNotNull("the newer file the budget fits stayed", spool.keptFile(other.key))
    }

    private fun assertHeldUntilDrainLimit(abandoned: Long, granted: Long, drainMs: Long) {
        val heldMs = (granted - abandoned) / NANOS_PER_MS
        assertTrue("the abandoned turns were given back after ${heldMs} ms, before the ${drainMs} ms drain limit", heldMs >= drainMs / 2)
    }

    private class KeyAsks : SpoolLockObserver {
        private val asked = Collections.synchronizedList(ArrayList<Long>())

        override fun locked(site: SpoolLockSite, waitNanos: Long, holdNanos: Long) {
            if (site == SpoolLockSite.KEY) asked += System.nanoTime() - holdNanos - waitNanos
        }

        fun before(instant: Long): Int = synchronized(asked) { asked.count { it < instant } }
    }

    private fun blockedOn(holder: Thread): Boolean =
        ManagementFactory.getThreadMXBean().dumpAllThreads(true, false).any { info ->
            info.threadState == Thread.State.BLOCKED && info.lockOwnerId == holder.id
        }

    private fun spool(
        host: ScriptedMediaHost,
        admission: MediaAdmission = MediaAdmission(),
        drainMs: Long = SHORT_DRAIN_MS,
        observer: SpoolLockObserver = SpoolLockObserver.None,
        budget: SpoolBudget = SpoolBudget(),
        stallMs: Long = STALL_MS,
        directory: File = temporary.newFolder(),
    ) = MediaSpool(
        directory, host.client, budget = budget, scope = scope, stallMs = stallMs, admission = admission, drainMs = drainMs, observer = observer,
    )

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: suspend () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val MIB = 1024 * 1024
        const val SMALL = 4_000
        const val HELD = 100_000L
        const val HTTP_NOT_FOUND = 404
        const val STALL_MS = 10_000L
        const val SHORT_DRAIN_MS = 100L
        const val LONG_DRAIN_MS = 60_000L
        const val OTHER_KEY_MS = 3_000L
        const val QUIET_MS = 300L
        const val EARLIER_RUN_MS = 60_000L
        const val ABANDON_MS = 200L
        const val PACED_BYTES_PER_S = 1_000_000L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        const val NANOS_PER_MS = 1_000_000L
    }
}
