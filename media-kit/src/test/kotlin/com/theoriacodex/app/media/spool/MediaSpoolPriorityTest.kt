package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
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

class MediaSpoolPriorityTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val request = SpoolRequest(URL, emptyMap())

    @After
    fun stop() = scope.cancel()

    @Test
    fun `an on-screen reader of a failed entry lends nothing to the download that replaces it (ADR 0234)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL)).apply { status = HTTP_NOT_FOUND }
        replacementWaitsForItsOwnTurn(host) { held -> held.awaitDriver() }
    }

    @Test
    fun `a reader stops counting the moment the failure is published, even while the publishing thread is held there (ADR 0234)`() = spoolTest {
        val host = ScriptedMediaHost(gif(SMALL)).apply { status = HTTP_NOT_FOUND }
        val published = CompletableDeferred<Unit>()
        val move = CountDownLatch(1)
        val gate = CompletableDeferred<Unit>()
        host.onRequest = { _, _ -> runBlocking { gate.await() } }
        val spool = spool(host, MediaAdmission())
        try {
            spool.open(request, AdmissionRole.ACTIVE) { held ->
                launch(Dispatchers.Unconfined) {
                    held.entry.state.first { it.outcome != null }
                    published.complete(Unit)
                    move.await()
                }
                gate.complete(Unit)
                published.await()
                assertNull(spool.audit().roles[request.key])
                move.countDown()
            }
        } finally {
            move.countDown()
        }
    }

    @Test
    fun `an on-screen reader of a discarded file lends nothing to the download that replaces it (ADR 0234)`() = spoolTest {
        replacementWaitsForItsOwnTurn(ScriptedMediaHost(gif(SMALL))) { held ->
            held.awaitComplete()
            held.discard(held.view)
        }
    }

    @Test
    fun `a key ranks by the readers of its unfinished entry alone, however opens, endings, role changes and closes interleave (ADR 0234)`() =
        spoolTest { repeat(SEEDS) { seed -> rankFollowsUnfinishedReaders(seed) } }

    @Test
    fun `a speculative reopen right after the last reader left keeps the place it reserved, while the cancelled download's queued step has not yet woken (ADR 0234, 0318)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1, stepLeaseMs = LONG_MS)
        val drivers = Executors.newSingleThreadExecutor()
        val driverScope = CoroutineScope(SupervisorJob() + drivers.asCoroutineDispatcher())
        val host = ScriptedMediaHost(gif(PAUSED_FILE))
        val policy = SpoolPolicy(firstChunk = PAUSED_CHUNK, maxChunk = PAUSED_CHUNK)
        val spool = MediaSpool(temporary.newFolder(), host.client, policy, scope = driverScope, stallMs = LONG_MS, admission = admission)
        val blocker = admission.transfer().apply { join(AdmissionRole.NEXT_SWIPE) }
        val blocking = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        val paused = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val firstGet = CountDownLatch(1)
        host.onRequest = { _, range -> if (range < 0) firstGet.await(LONG_MS, TimeUnit.MILLISECONDS) }
        try {
            val firstLease = CompletableDeferred<SpoolLease>()
            val first = launch { spool.open(request, AdmissionRole.DISTANT_PREFETCH) { lease -> firstLease.complete(lease); awaitCancellation() } }
            val lease = firstLease.await()
            until { host.requests.size == 1 }
            launch { blocker.withTurn { blocking.complete(Unit); unblock.await() } }
            until { admission.waitingSteps == 1 }
            firstGet.countDown()
            lease.views.first { it.contiguousPrefix > 0 }
            blocking.await()
            until { admission.waitingSteps == 1 }
            val cancelledDriver = checkNotNull(lease.entry.transfer)
            drivers.execute { paused.countDown(); resume.await() }
            paused.await()
            first.cancelAndJoin()

            val otherStarted = CompletableDeferred<Unit>()
            val otherDone = CompletableDeferred<Unit>()
            val other = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            val reopened = CompletableDeferred<SpoolLease>()
            val jobs = admission.batch {
                listOf(
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        spool.open(request, AdmissionRole.DISTANT_PREFETCH) { reopen -> reopened.complete(reopen); reopen.awaitComplete() }
                    },
                    launch(start = CoroutineStart.UNDISPATCHED) { other.withTurn { otherStarted.complete(Unit); otherDone.await() } },
                )
            }
            assertEquals(SpoolOrigin.STARTED, reopened.await().origin)
            resume.countDown()
            cancelledDriver.join()
            delay(QUIET_MS)
            val before = host.requests.size
            unblock.complete(Unit)
            until { host.requests.size > before || otherStarted.isCompleted }
            assertEquals("the step queued after the reopen went first", before + 1, host.requests.size)
            otherDone.complete(Unit)
            assertArrayEquals(host.bytes, reopened.await().awaitComplete().readBytes())
            jobs.joinAll()
        } finally {
            firstGet.countDown()
            resume.countDown()
            unblock.complete(Unit)
            driverScope.cancel()
            drivers.shutdown()
        }
    }

    @Test
    fun `when speculative opens of a new file attach together, the download starts with the reservation one of them made, whichever reaches the spool first (ADR 0234, 0318)`() = spoolTest {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1, stepLeaseMs = LONG_MS)
        val io = ReversingDispatcher()
        val bothQueued = CountDownLatch(1)
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = LONG_MS, admission = admission, io = io)
        val blocker = admission.transfer().apply { join(AdmissionRole.NEXT_SWIPE) }
        val blocking = CompletableDeferred<Unit>()
        val unblock = CompletableDeferred<Unit>()
        try {
            launch { blocker.withTurn { blocking.complete(Unit); unblock.await() } }
            blocking.await()
            val other = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            val otherStarted = CompletableDeferred<Unit>()
            val otherDone = CompletableDeferred<Unit>()
            val leases = List(2) { CompletableDeferred<SpoolLease>() }
            val jobs = admission.batch {
                leases.map { leased ->
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        spool.open(request, AdmissionRole.DISTANT_PREFETCH, seed = { bothQueued.await(); false }) { lease -> leased.complete(lease); lease.awaitComplete() }
                    }
                } + launch(start = CoroutineStart.UNDISPATCHED) { other.withTurn { otherStarted.complete(Unit); otherDone.await() } }
            }
            io.release()
            bothQueued.countDown()
            leases.awaitAll()
            delay(QUIET_MS)
            unblock.complete(Unit)
            until { host.requests.isNotEmpty() || otherStarted.isCompleted }
            assertEquals("the step queued after both opens went first", 1, host.requests.size)
            otherDone.complete(Unit)
            jobs.joinAll()
        } finally {
            io.release()
            bothQueued.countDown()
            unblock.complete(Unit)
        }
    }

    private class ReversingDispatcher : CoroutineDispatcher() {
        private val held = ArrayList<Runnable>()
        private var holding = true

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val passes = synchronized(this) { !holding || !held.add(block) }
            if (passes) Dispatchers.IO.dispatch(context, block)
        }

        fun release() {
            val tasks = synchronized(this) { holding = false; held.toList().also { held.clear() } }
            tasks.asReversed().forEach(Runnable::run)
        }
    }

    private suspend fun CoroutineScope.replacementWaitsForItsOwnTurn(host: ScriptedMediaHost, end: suspend (SpoolLease) -> Unit) {
        val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1, stepLeaseMs = LONG_MS)
        val spool = spool(host, admission)
        spool.open(request, AdmissionRole.ACTIVE) { held ->
            end(held)
            host.status = null
            val occupied = CompletableDeferred<Unit>()
            val vacate = CompletableDeferred<Unit>()
            val other = admission.transfer().apply { join(AdmissionRole.DISTANT_PREFETCH) }
            launch { other.withTurn { occupied.complete(Unit); vacate.await() } }
            occupied.await()
            val before = host.requests.size
            val replacement = launch { spool.open(request, AdmissionRole.DISTANT_PREFETCH) { it.awaitComplete() } }
            delay(QUIET_MS)
            assertEquals("the replacement overtook the speculative ceiling", before, host.requests.size)
            vacate.complete(Unit)
            replacement.join()
        }
    }

    private suspend fun CoroutineScope.rankFollowsUnfinishedReaders(seed: Int) {
        val random = Random(seed)
        val host = ScriptedMediaHost(gif(SMALL))
        val spool = spool(host, MediaAdmission(turns = READERS, maxSpeculativeInFlight = READERS))
        val readers = mutableListOf<Reader>()
        repeat(STEPS) { step ->
            val action = random.nextInt(ACTIONS)
            when {
                readers.isEmpty() || action == OPEN && readers.size < READERS -> readers += open(spool, host, random)
                action == CHANGE_ROLE -> readers.random(random).lease.role = AdmissionRole.entries.random(random)
                action == DISCARD -> readers.random(random).lease.let { it.discard(it.view) }
                else -> readers.removeAt(random.nextInt(readers.size)).close()
            }
            val unfinished = readers.map { it.lease }.filter { it.entry.state.value.outcome == null }
            val roles = spool.audit().roles
            assertEquals("seed $seed, step $step", unfinished.maxOfOrNull { it.role }, roles[request.key])
            assertTrue("seed $seed, step $step: an open reader lost the key's transfer", readers.isEmpty() || request.key in roles)
        }
        readers.forEach { it.close() }
        spool.awaitQuiescent()
    }

    private suspend fun CoroutineScope.open(spool: MediaSpool, host: ScriptedMediaHost, random: Random): Reader {
        val ending = random.nextInt(ENDINGS)
        host.status = HTTP_NOT_FOUND.takeIf { ending == FAILS }
        host.stalls = if (ending == STAYS_UNFINISHED) 1 else 0
        val asked = host.requests.size
        val leased = CompletableDeferred<SpoolLease>()
        val done = CompletableDeferred<Unit>()
        val job = launch {
            spool.open(request, AdmissionRole.entries.random(random)) { lease ->
                leased.complete(lease)
                done.await()
            }
        }
        val lease = leased.await()
        if (lease.origin == SpoolOrigin.STARTED) {
            if (ending == STAYS_UNFINISHED) until { host.requests.size > asked } else lease.awaitDriver()
        }
        return Reader(lease, done, job)
    }

    private suspend fun SpoolLease.awaitDriver() = checkNotNull(entry.transfer).join()

    private class Reader(val lease: SpoolLease, private val done: CompletableDeferred<Unit>, private val job: Job) {
        suspend fun close() {
            done.complete(Unit)
            job.join()
        }
    }

    private fun spool(host: ScriptedMediaHost, admission: MediaAdmission) =
        MediaSpool(temporary.newFolder(), host.client, scope = scope, stallMs = LONG_MS, admission = admission)

    private fun spoolTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { block() } }

    private suspend fun until(condition: () -> Boolean) {
        while (!condition()) delay(POLL_MS)
    }

    private companion object {
        const val URL = "https://media.example/image.gif"
        const val SMALL = 4_000
        const val PAUSED_FILE = 256 * 1024
        const val PAUSED_CHUNK = 16L * 1024
        const val HTTP_NOT_FOUND = 404
        const val SEEDS = 40
        const val STEPS = 30
        const val READERS = 4
        const val ACTIONS = 4
        const val OPEN = 0
        const val CHANGE_ROLE = 1
        const val DISCARD = 2
        const val ENDINGS = 3
        const val FAILS = 0
        const val STAYS_UNFINISHED = 1
        const val LONG_MS = 30_000L
        const val QUIET_MS = 300L
        const val POLL_MS = 2L
        const val TIMEOUT_MS = 60_000L
    }
}
