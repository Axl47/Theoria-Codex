package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.spool.ScriptedMediaHost.Companion.URL
import java.io.File
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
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
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaSpoolCoordinatorTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())
    private val other = SpoolRequest("$URL?other", emptyMap())
    private val third = SpoolRequest("$URL?third", emptyMap())

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `an eviction that skips a victim in DRAIN or PREPARE runs again when that op ends (ADR 0236)`() = spoolTest {
        val host = ScriptedMediaHost(gif(MIB), acceptsRanges = false).apply { ignoresCancel = true }
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1), drainMs = LONG_DRAIN_MS)
        host.holdWholeAfter = HELD
        val drainingEntry = CompletableDeferred<SpoolEntry>()
        val draining = scope.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { host.heldBodies.get() > 0 }
                drainingEntry.complete(lease.entry)
            }
        }
        try {
            val entry = drainingEntry.await()
            until { entry.transfer == null && request.key in spool.busyKeys() }
            spool.open(other, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(gif(SMALL)); true }) { lease ->
                assertEquals(SpoolOrigin.COMPLETE, lease.origin)
            }
            until { spool.isRetentionIdle() && spool.busyKeys() == setOf(request.key) }
            assertNotNull("newer file survived while draining key was skipped", spool.keptFile(other.key))
        } finally {
            host.release()
        }
        draining.await()
        withTimeout(OTHER_KEY_MS) { spool.awaitQuiescent() }
        assertTrue("after DRAIN ended, retention evicted the over-budget entry", spool.tracked().size <= 1)
        assertNotNull("newer file remained after retention settled", spool.keptFile(other.key))
        assertNull("draining key was evicted once its drain ended", spool.tracked()[request.key])

        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val seed = { file: File -> copying.countDown(); finish.await(); file.writeBytes(gif(SMALL)); true }
        val opener = scope.async { spool.open(third, AdmissionRole.ACTIVE, seed = seed) { } }
        try {
            copying.await()
            opener.cancel()
            withTimeout(OTHER_KEY_MS) { opener.join() }
            spool.open(other, AdmissionRole.ACTIVE) { lease -> assertEquals(SpoolOrigin.COMPLETE, lease.origin) }
            until { spool.isRetentionIdle() && spool.busyKeys() == setOf(third.key) }
            assertNotNull("existing file remained while PREPARE ran", spool.keptFile(other.key))
        } finally {
            finish.countDown()
        }
        withTimeout(OTHER_KEY_MS) { spool.awaitQuiescent() }
        assertEquals("budget held at rest after PREPARE ended", 1, spool.tracked().size)
        assertNotNull("landed seed stayed and evicted the older entry", spool.keptFile(third.key))
        assertNull("older entry was evicted by the post-PREPARE retention pass", spool.keptFile(other.key))
    }

    @Test
    fun `an eviction that leaves out an earlier run's file in PREPARE counts it when PREPARE ends without a lease (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val armed = AtomicBoolean()
        val directory = object : File(temporary.newFolder().path) {
            override fun listFiles(): Array<File>? {
                if (armed.get() && Thread.currentThread().stackTrace.any { it.methodName == "newEntry" } && armed.compareAndSet(true, false)) {
                    entered.complete(Unit)
                    release.await()
                }
                return super.listFiles()
            }
        }
        File(directory, request.key).apply { writeBytes(bytes); setLastModified(System.currentTimeMillis() - EARLIER_RUN_MS) }
        val spool = MediaSpool(directory, host.client, budget = SpoolBudget(maxFiles = 1), scope = scope, stallMs = STALL_MS, admission = MediaAdmission())
        armed.set(true)
        val opener = scope.async { spool.open(request, AdmissionRole.ACTIVE) { } }
        try {
            withTimeout(OTHER_KEY_MS) { entered.await() }
            assertTrue("earlier-run key is in PREPARE", request.key in spool.busyKeys())
            spool.open(other, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { lease ->
                assertEquals(SpoolOrigin.COMPLETE, lease.origin)
            }
            until { spool.isRetentionIdle() && spool.busyKeys() == setOf(request.key) }
            assertTrue("earlier-run file was left untouched while PREPARE held its key", File(directory, request.key).isFile)
            opener.cancel()
            withTimeout(OTHER_KEY_MS) { opener.join() }
        } finally {
            release.countDown()
        }
        withTimeout(OTHER_KEY_MS) { spool.awaitQuiescent() }
        assertEquals("only one file fits the budget at rest", 1, directory.listFiles().orEmpty().count(File::isFile))
        assertEquals("the one tracked survivor fits the budget", 1, spool.tracked().size)
    }

    @Test
    fun `stateLock and entry monitor cannot be nested in either order (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val spool = spool(host)
        val entry = spool.open(request, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { it.entry }
        spool.awaitQuiescent()
        try {
            spool.withStateLockForTest { entry.retire() }
            fail("expected stateLock -> entry monitor to throw")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("stateLock"))
        }
        try {
            entry.withMonitorForTest { spool.withStateLockForTest { } }
            fail("expected entry monitor -> stateLock to throw")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("SpoolEntry monitor"))
        }
    }

    @Test
    fun `a waiter cancelled at publication or handoff releases any lease attached for it across PREPARE, DRAIN-kept and PURGE handoff (ADR 0233, 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val gate = GatedDispatcher(Dispatchers.IO)
        val admission = MediaAdmission()
        val spool = MediaSpool(temporary.newFolder(), host.client, budget = SpoolBudget(maxFiles = 2), scope = scope, stallMs = STALL_MS, admission = admission, drainMs = LONG_DRAIN_MS, io = gate)

        val copying = CountDownLatch(1)
        val finishSeed = CountDownLatch(1)
        val prepareWaiter = scope.launch {
            spool.open(request, AdmissionRole.ACTIVE, seed = { file -> copying.countDown(); finishSeed.await(); file.writeBytes(bytes); true }) { }
        }
        try {
            copying.await()
            gate.holdNext()
            finishSeed.countDown()
            gate.awaitHeld()
            assertEquals("PREPARE attached a lease before waiter resumed", 1, spool.trackedNow()[request.key]?.leases?.value?.size)
            prepareWaiter.cancel()
            gate.releaseAll()
            withTimeout(OTHER_KEY_MS) { prepareWaiter.join() }
            withTimeout(OTHER_KEY_MS) { spool.awaitQuiescent() }
        } finally {
            finishSeed.countDown()
            gate.releaseAll()
        }
        assertTrue("PREPARE waiter lease released", spool.tracked()[request.key]?.leases?.value.orEmpty().isEmpty())
        assertEquals("PREPARE reader count is zero", 0, spool.tracked()[request.key]?.state?.value?.readers ?: 0)
        assertTrue("admission idle after PREPARE cancel", admission.idle)

        val drainHost = ScriptedMediaHost(gif(MIB), acceptsRanges = false).apply { holdWholeAfter = HELD; ignoresCancel = true }
        val drainGate = GatedDispatcher(Dispatchers.IO)
        val drainAdmission = MediaAdmission()
        val drainSpool = MediaSpool(temporary.newFolder(), drainHost.client, scope = scope, stallMs = STALL_MS, admission = drainAdmission, drainMs = LONG_DRAIN_MS, io = drainGate)
        val drainingEntry = CompletableDeferred<SpoolEntry>()
        val first = scope.async {
            drainSpool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { drainHost.heldBodies.get() > 0 }
                drainingEntry.complete(lease.entry)
            }
        }
        try {
            val entry = drainingEntry.await()
            until { entry.transfer == null && request.key in drainSpool.busyKeys() }
            val drainWaiter = scope.launch { drainSpool.open(request, AdmissionRole.ACTIVE) { } }
            until { drainSpool.pendingWaiters(request.key) == 1 }
            drainGate.holdNext()
            drainHost.release()
            drainGate.awaitHeld()
            val heldAfterDrain = drainSpool.trackedNow()[request.key]
            assertTrue("DRAIN kept the same entry and attached the waiter's lease before resume", heldAfterDrain === entry && heldAfterDrain.leases.value.size == 1)
            drainWaiter.cancel()
            drainGate.releaseAll()
            withTimeout(OTHER_KEY_MS) { drainWaiter.join() }
            first.await()
            withTimeout(OTHER_KEY_MS) { drainSpool.awaitQuiescent() }
        } finally {
            drainHost.release()
            drainGate.releaseAll()
        }
        assertTrue("DRAIN-kept waiter lease released", drainSpool.tracked()[request.key]?.leases?.value.orEmpty().isEmpty())
        assertEquals("DRAIN-kept reader count is zero", 0, drainSpool.tracked()[request.key]?.state?.value?.readers ?: 0)
        assertTrue("admission idle after DRAIN-kept cancel", drainAdmission.idle)

        val purgeGate = GatedDispatcher(Dispatchers.IO)
        val purgeAdmission = MediaAdmission()
        val purgeSpool = MediaSpool(temporary.newFolder(), host.client, budget = SpoolBudget(maxFiles = 1), scope = scope, stallMs = STALL_MS, admission = purgeAdmission, io = purgeGate)
        val fenced = purgeSpool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry }
        val entered = CountDownLatch(1)
        val releaseFence = CountDownLatch(1)
        val holder = thread { synchronized(fenced) { entered.countDown(); releaseFence.await() } }
        entered.await()
        try {
            purgeSpool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            until { blockedOn(holder) }
            val handoffSeedStarted = CountDownLatch(1)
            val handoffSeedFinish = CountDownLatch(1)
            val purgeWaiter = scope.launch {
                purgeSpool.open(request, AdmissionRole.ACTIVE, seed = { file -> handoffSeedStarted.countDown(); handoffSeedFinish.await(); file.writeBytes(bytes); true }) { }
            }
            until { purgeSpool.pendingWaiters(request.key) == 1 }
            releaseFence.countDown()
            handoffSeedStarted.await()
            purgeGate.holdNext()
            handoffSeedFinish.countDown()
            purgeGate.awaitHeld()
            assertEquals("PURGE->PREPARE handoff attached the waiter's lease before resume", 1, purgeSpool.trackedNow()[request.key]?.leases?.value?.size)
            purgeWaiter.cancel()
            purgeGate.releaseAll()
            withTimeout(OTHER_KEY_MS) { purgeWaiter.join() }
            withTimeout(OTHER_KEY_MS) { purgeSpool.awaitQuiescent() }
        } finally {
            releaseFence.countDown()
            purgeGate.releaseAll()
        }
        assertTrue("PURGE handoff waiter lease released", purgeSpool.tracked().values.all { it.leases.value.isEmpty() && it.state.value.readers == 0 })
        assertTrue("admission idle after PURGE handoff cancel", purgeAdmission.idle)
    }

    @Test
    fun `a complete entry whose driver has not exited yet still drains and releases abandoned turns on detach (ADR 0236)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1, stepLeaseMs = LONG_DRAIN_MS)
        val host = ScriptedMediaHost(gif(MIB), bytesPerSecond = PACED_BYTES_PER_S).apply {
            holdRanges = true
            ignoresCancel = true
        }
        val spool = spool(host, admission = admission, drainMs = SHORT_DRAIN_MS, stallMs = LONG_DRAIN_MS)
        val granted = AtomicLong()
        val closed = AtomicLong()
        val driver = try {
            val waiting = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            var probe: Job? = null
            val driver = spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { host.heldBodies.get() > 0 }
                val entry = lease.entry
                entry.update { SpoolState.complete(MIB.toLong(), it.policy).attach() }
                assertEquals(SpoolOutcome.Complete, entry.state.value.outcome)
                assertNotNull("driver is still active when entry becomes Complete", entry.transfer)
                probe = scope.launch {
                    until { entry.leases.value.isEmpty() }
                    closed.set(System.nanoTime())
                    waiting.withTurn { granted.set(System.nanoTime()) }
                }
                checkNotNull(entry.transfer)
            }
            assertTrue("driver was still alive when drain timed out", !driver.isCompleted)
            withTimeout(OTHER_KEY_MS) { checkNotNull(probe).join() }
            val heldMs = (granted.get() - closed.get()) / NANOS_PER_MS
            assertTrue("abandoned turn held until drain limit ($heldMs ms)", heldMs >= SHORT_DRAIN_MS / 2)
            driver
        } finally {
            host.release()
        }
        driver.join()
    }

    @Test
    fun `a key reopened in a loop does not keep clear alive (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(gif(MIB), acceptsRanges = false).apply { ignoresCancel = true }
        val clearSnap = CompletableDeferred<Unit>()
        val spool = MediaSpool(
            temporary.newFolder(), host.client, scope = scope, stallMs = STALL_MS, admission = MediaAdmission(), drainMs = LONG_DRAIN_MS,
            observer = { site, _, _ -> if (site == SpoolLockSite.CLEAR) clearSnap.complete(Unit) },
        )
        spool.open(other, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
        spool.awaitQuiescent()
        host.holdWholeAfter = HELD
        val drainingEntry = CompletableDeferred<SpoolEntry>()
        val draining = scope.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                until { host.heldBodies.get() > 0 }
                drainingEntry.complete(lease.entry)
            }
        }
        val successorReady = CompletableDeferred<Unit>()
        val releaseSuccessor = CompletableDeferred<Unit>()
        val running = AtomicBoolean(true)
        var loop: Job? = null
        try {
            val entry = drainingEntry.await()
            until { entry.transfer == null && request.key in spool.busyKeys() }
            val clearing = scope.async { spool.clear() }
            clearSnap.await()
            assertTrue("draining key was in ops when clear snapshotted", request.key in spool.busyKeys())
            val firstReopen = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) {
                    successorReady.complete(Unit)
                    releaseSuccessor.await()
                }
            }
            loop = scope.launch {
                successorReady.await()
                while (running.get()) {
                    spool.open(request, AdmissionRole.ACTIVE) { delay(POLL_MS) }
                }
            }
            until { spool.pendingWaiters(request.key) == 1 }
            host.release()
            draining.await()
            withTimeout(OTHER_KEY_MS) { successorReady.await() }
            withTimeout(OTHER_KEY_MS) { clearing.await() }
            assertNull("idle key was cleared while busy key transitioned to a live lease", spool.keptFile(other.key))
            assertTrue("clear returned while the successor lease was still open", !firstReopen.isCompleted && running.get())
            releaseSuccessor.complete(Unit)
            firstReopen.await()
        } finally {
            host.release()
            releaseSuccessor.complete(Unit)
            running.set(false)
            loop?.join()
        }
        spool.awaitQuiescent()
    }

    @Test
    fun `a seed that lands with a live waiter evicts an older idle file while the new lease stays open (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1))
        val closeA = CompletableDeferred<Unit>()
        val aReady = CompletableDeferred<Unit>()
        val openA = scope.async {
            spool.open(request, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) {
                aReady.complete(Unit)
                closeA.await()
            }
        }
        aReady.await()
        val copyingB = CountDownLatch(1)
        val finishB = CountDownLatch(1)
        val bReady = CompletableDeferred<Unit>()
        val closeB = CompletableDeferred<Unit>()
        val openB = scope.async {
            spool.open(other, AdmissionRole.ACTIVE, seed = { file -> copyingB.countDown(); finishB.await(); file.writeBytes(bytes); true }) { lease ->
                assertEquals(SpoolOrigin.COMPLETE, lease.origin)
                bReady.complete(Unit)
                closeB.await()
            }
        }
        try {
            copyingB.await()
            closeA.complete(Unit)
            openA.await()
            until { spool.isRetentionIdle() && spool.busyKeys() == setOf(other.key) }
            assertNotNull("A stayed on disk while B was still in PREPARE", spool.keptFile(request.key))
            finishB.countDown()
            withTimeout(OTHER_KEY_MS) { bReady.await() }
            withTimeout(OTHER_KEY_MS) { spool.awaitQuiescent() }
            assertNull("A was evicted while B remained leased", spool.keptFile(request.key))
            assertNotNull("B remained on disk while leased", spool.keptFile(other.key))
        } finally {
            closeA.complete(Unit)
            finishB.countDown()
            closeB.complete(Unit)
        }
        openB.await()
        spool.awaitQuiescent()
    }

    @Test
    fun `cancelling queued opens unlinks them from the slow op before it finishes (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val spool = spool(host)
        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val first = scope.async {
            spool.open(request, AdmissionRole.ACTIVE, seed = { file -> copying.countDown(); finish.await(); file.writeBytes(bytes); true }) { }
        }
        try {
            copying.await()
            assertEquals(1, spool.pendingWaiters(request.key))
            repeat(CANCELLED_WAITER_BURST) {
                val waiter = scope.launch { spool.open(request, AdmissionRole.ACTIVE) { } }
                until { spool.pendingWaiters(request.key) >= 2 }
                waiter.cancel()
                withTimeout(OTHER_KEY_MS) { waiter.join() }
            }
            assertEquals("every cancelled waiter unlinked while PREPARE stayed gated", 1, spool.pendingWaiters(request.key))
        } finally {
            finish.countDown()
        }
        first.await()
        spool.awaitQuiescent()
        assertEquals(0, spool.pendingWaiters(request.key))
    }

    @Test
    fun `an opener arriving while a key purges attaches without starving under continuous opens and evictions (ADR 0233, 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val spool = spool(host, budget = SpoolBudget(maxFiles = 1))
        val fenced = spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete(); lease.entry }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(fenced) { entered.countDown(); release.await() } }
        entered.await()
        val churning = AtomicBoolean(true)
        var churn: Job? = null
        val reopened = try {
            spool.open(other, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete() }
            until { blockedOn(holder) }
            val reopened = scope.async {
                spool.open(request, AdmissionRole.ACTIVE) { lease -> lease.awaitComplete().readBytes() }
            }
            until { spool.pendingWaiters(request.key) == 1 }
            churn = scope.launch {
                val targets = listOf(request, other, third)
                var index = 0
                while (churning.get()) {
                    val target = targets[index++ % targets.size]
                    spool.open(target, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
                }
            }
            delay(QUIET_MS)
            release.countDown()
            withTimeout(OTHER_KEY_MS) { reopened.await() }
        } finally {
            release.countDown()
            churning.set(false)
            churn?.join()
        }
        assertArrayEquals(bytes, reopened)
        spool.awaitQuiescent()
    }

    @Test
    fun `out-of-order markCurrent calls keep the latest page protected (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val gate = GatedDispatcher(Dispatchers.IO)
        val spool = MediaSpool(temporary.newFolder(), host.client, budget = SpoolBudget(maxFiles = 1), scope = scope, stallMs = STALL_MS, admission = MediaAdmission(), io = gate)
        spool.open(request, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
        spool.open(other, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
        spool.awaitQuiescent()
        spool.open(request, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
        spool.awaitQuiescent()
        spool.markCurrent(listOf(request.key, other.key))
        spool.open(other, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
        spool.awaitQuiescent()
        assertNotNull(spool.keptFile(request.key))
        assertNotNull(spool.keptFile(other.key))

        gate.holdNext()
        val staleCall = scope.launch { spool.markCurrent(listOf(request.key)) }
        gate.awaitHeld()
        spool.markCurrent(listOf(other.key))
        gate.releaseAll()
        withTimeout(OTHER_KEY_MS) { staleCall.join() }

        spool.open(third, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
        withTimeout(OTHER_KEY_MS) { spool.awaitQuiescent() }
        assertNotNull("newer markCurrent call protected other", spool.keptFile(other.key))
        assertNull("stale markCurrent call did not overwrite newer protection", spool.keptFile(request.key))
    }

    @Test
    fun `detaching a lingering lease on a replaced failed entry does not disturb the replacement op or entry (ADR 0233, 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes).apply { status = HTTP_NOT_FOUND }
        val admission = MediaAdmission()
        val spool = spool(host, admission = admission)
        val failedReady = CompletableDeferred<SpoolEntry>()
        val closeOld = CompletableDeferred<Unit>()
        val oldReader = scope.async {
            spool.open(request, AdmissionRole.ACTIVE) { lease ->
                assertTrue(runCatching { lease.awaitComplete() }.exceptionOrNull() is SpoolFailure.Http)
                failedReady.complete(lease.entry)
                closeOld.await()
            }
        }
        val oldEntry = failedReady.await()
        host.status = null
        val copying = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val replacement = scope.async {
            spool.open(request, AdmissionRole.ACTIVE, seed = { file -> copying.countDown(); finish.await(); file.writeBytes(bytes); true }) { lease ->
                lease.awaitComplete().readBytes()
            }
        }
        try {
            copying.await()
            assertTrue("replacement PREPARE owns ops[key]", request.key in spool.busyKeys())
            closeOld.complete(Unit)
            withTimeout(OTHER_KEY_MS) { oldReader.await() }
            assertTrue("old lease detach did not clear or clobber replacement PREPARE", request.key in spool.busyKeys() && !replacement.isCompleted)
            finish.countDown()
            assertArrayEquals(bytes, withTimeout(OTHER_KEY_MS) { replacement.await() })
        } finally {
            closeOld.complete(Unit)
            finish.countDown()
        }
        withTimeout(OTHER_KEY_MS) { spool.awaitQuiescent() }
        assertTrue("old entry has no lingering lease", oldEntry.leases.value.isEmpty() && oldEntry.state.value.readers == 0)
        assertTrue("admission idle after replacement", admission.idle)
        assertArrayEquals(bytes, spool.keptFile(request.key)?.readBytes())
    }

    @Test
    fun `a clear or open cancelled while waiting on a contended stateLock changes nothing once the lock is released (ADR 0236)`() = spoolTest {
        val bytes = gif(SMALL)
        val host = ScriptedMediaHost(bytes)
        val spool = spool(host)
        spool.open(request, AdmissionRole.ACTIVE, seed = { file -> file.writeBytes(bytes); true }) { }
        spool.awaitQuiescent()
        val holding = CountDownLatch(1)
        val release = CountDownLatch(1)
        val seeds = AtomicInteger()
        val holder = thread { spool.withStateLockForTest { holding.countDown(); release.await() } }
        holding.await()
        val (clearing, opening) = try {
            val clearing = scope.launch { spool.clear() }
            val opening = scope.launch { spool.open(other, AdmissionRole.ACTIVE, seed = { file -> seeds.incrementAndGet(); file.writeBytes(bytes); true }) { } }
            until { blockedCount(holder) == 2 }
            clearing.cancel()
            opening.cancel()
            clearing to opening
        } finally {
            release.countDown()
        }
        withTimeout(OTHER_KEY_MS) { clearing.join(); opening.join() }
        spool.awaitQuiescent()
        assertNotNull("cancelled clear deleted nothing after waiting on stateLock", spool.keptFile(request.key))
        assertEquals("cancelled open ran no seed after waiting on stateLock", 0, seeds.get())
        assertNull("cancelled open left no entry for other", spool.tracked()[other.key])
    }

    private class GatedDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher() {
        private val hold = AtomicBoolean()
        private val held = ArrayDeque<Pair<CoroutineContext, Runnable>>()
        private var arrived = CompletableDeferred<Unit>()

        fun holdNext() = synchronized(held) {
            arrived = CompletableDeferred()
            hold.set(true)
        }

        suspend fun awaitHeld() = synchronized(held) { arrived }.await()

        fun releaseAll() {
            val pending = synchronized(held) {
                hold.set(false)
                ArrayList(held).also { held.clear() }
            }
            pending.forEach { (context, block) -> delegate.dispatch(context, block) }
        }

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (hold.compareAndSet(true, false)) {
                synchronized(held) {
                    held.addLast(context to block)
                    arrived.complete(Unit)
                }
            } else {
                delegate.dispatch(context, block)
            }
        }
    }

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
            until { spool.isRetentionIdle() && spool.busyKeys().isEmpty() }
            assertEquals("the new download's lease was attached", 1, spool.trackedNow()[other.key]?.leases?.value?.size)
            assertNotNull("a download with no bytes yet evicted the cached file", spool.keptFile(request.key))
            opening.cancel()
            opening.join()
            spool.awaitQuiescent()
            assertNull("the cancelled download left an entry", spool.trackedNow()[other.key])
            assertNotNull("the cancelled download left the cached file evicted", spool.keptFile(request.key))
        } finally {
            gate.countDown()
        }
    }

    private fun blockedOn(holder: Thread): Boolean = blockedCount(holder) > 0

    private fun blockedCount(holder: Thread): Int =
        ManagementFactory.getThreadMXBean().dumpAllThreads(true, false).count { info ->
            info.threadState == Thread.State.BLOCKED && info.lockOwnerId == holder.id
        }

    private fun spool(
        host: ScriptedMediaHost,
        admission: MediaAdmission = MediaAdmission(),
        drainMs: Long = SHORT_DRAIN_MS,
        budget: SpoolBudget = SpoolBudget(),
        stallMs: Long = STALL_MS,
    ) = MediaSpool(temporary.newFolder(), host.client, budget = budget, scope = scope, stallMs = stallMs, admission = admission, drainMs = drainMs)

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
        const val QUIET_MS = 250L
        const val EARLIER_RUN_MS = 60_000L
        const val PACED_BYTES_PER_S = 1_000_000L
        const val TIMEOUT_MS = 30_000L
        const val POLL_MS = 5L
        const val CANCELLED_WAITER_BURST = 20
        const val NANOS_PER_MS = 1_000_000L
    }
}
