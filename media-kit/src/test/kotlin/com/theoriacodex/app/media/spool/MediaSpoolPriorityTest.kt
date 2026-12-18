package com.theoriacodex.app.media.spool

import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import java.util.concurrent.CountDownLatch
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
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
