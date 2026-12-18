package com.theoriacodex.app.media.spool

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoolStatePropertyTest {
    @Test
    fun `seeded random interleavings with faults and pauses never expose a hole or a second version, never shrink a transfer's prefix, never change a set outcome and always finish (ADR 0232)`() {
        val runs = List(SEEDS) { seed -> SpoolSimulation(seed).apply { run() } }
        assertEquals(SpoolOutcome.entries.toSet(), runs.mapNotNull(SpoolSimulation::outcome).toSet())
        assertTrue(runs.any { it.outcome == SpoolOutcome.Failed && it.failure != null })
        assertTrue(runs.any { it.resumes > 0 })
    }

    private companion object {
        const val SEEDS = 400
    }
}

private enum class Reply { Partial, Ignored, Unavailable, Throttled }

private class SpoolSimulation(private val seed: Int) {
    private val random = Random(seed)
    private val policy = SpoolPolicy(maxBytes = MAX_BYTES.toLong(), firstChunk = 64, maxChunk = 1_024)
    private val length = when (random.nextInt(SIZES)) {
        0 -> random.nextInt(MAX_BYTES + 1, MAX_BYTES + OVERSIZE)
        1 -> MAX_BYTES
        else -> random.nextInt(1, 20_000)
    }
    private val kind = random.nextInt(KINDS)
    private var serverVersion = 1
    private var versionChanges = 0
    private val versions = mutableMapOf<Long, Int>()
    private val files = mutableMapOf<Long, IntArray>()
    private val workers = mutableListOf<Worker>()
    private val issued = mutableListOf<Long>()
    private var state = SpoolState.start(policy).attach()
    private var seen = state.view
    private var now = 0L
    private val timers = mutableSetOf<Long>()
    private var rangesRefused = false
    var outcome: SpoolOutcome? = null
        private set
    val failure: SpoolFailure? get() = state.failure
    var resumes = 0
        private set

    private class Worker(val claimId: Long, var transferId: Long, val sequential: Boolean) {
        var version: Int? = null
        var pending: SpoolGrant.Write? = null
        var released = false
    }

    fun run() {
        repeat(RANDOM_STEPS) { randomStep() }
        var steps = 0
        while (state.outcome == null) {
            assertTrue("seed $seed did not finish within $DRIVE_STEPS drive steps", ++steps < DRIVE_STEPS)
            driveStep()
        }
        repeat(SETTLE_STEPS) { randomStep() }
        lateEvents()
        if (state.outcome == SpoolOutcome.Complete) {
            assertTrue("seed $seed completed past the byte cap", length <= policy.maxBytes)
            assertEquals("seed $seed", length.toLong(), state.contiguousPrefix)
            assertWritten(SpoolSpan(0, length.toLong()))
        }
    }

    private fun randomStep() {
        tick(random.nextLong(MAX_TICK_NANOS))
        when (random.nextInt(12)) {
            0, 1 -> claim(random.nextInt(1, 5))
            2 -> workers.randomOrNull(random)?.let(::release)
            3 -> if (versionChanges < MAX_VERSION_CHANGES && random.nextInt(4) == 0) {
                serverVersion++
                versionChanges++
            }
            4 -> workers.randomOrNull(random)?.takeIf { random.nextInt(DROP_ODDS) == 0 }?.let { worker ->
                finish(worker) { it.attemptFailed(worker.claimId, SpoolFailure.Transport(IOException("seed $seed dropped")), now) }
            }
            5 -> if (state.outcome == null && random.nextInt(LOST_ODDS) == 0) {
                state = state.lost(SpoolFailure.Transport(IOException("seed $seed lost its file")))
            }
            else -> workers.randomOrNull(random)?.let { act(it, reply()) }
        }
        verify()
    }

    private fun reply(): Reply = when (random.nextInt(16)) {
        0, 1 -> Reply.Ignored
        2 -> Reply.Unavailable
        3 -> Reply.Throttled
        else -> Reply.Partial
    }

    private fun driveStep() {
        tick(DRIVE_TICK_NANOS)
        if (state.claims.size < DRIVE_CONNECTIONS) claim(DRIVE_CONNECTIONS)
        workers.toList().forEach { act(it, Reply.Partial) }
        verify()
    }

    private fun tick(nanos: Long) {
        now += nanos
        timers.filter { it <= now }.forEach { due ->
            timers -= due
            if (state.pausedUntil == due) resumes++
            state = state.resumed(due)
        }
    }

    private fun claim(connections: Int) {
        val before = state
        val (next, claim) = state.claimNext(connections)
        if (before.pausedUntil != null) {
            assertNull("seed $seed claimed while paused", claim)
            assertEquals("seed $seed changed while paused", before, next)
        }
        state = next
        if (claim != null) {
            workers += Worker(claim.id, state.transferId, claim.sequential)
            issued += claim.id
        }
    }

    private fun lateEvents() {
        val cause = SpoolFailure.Transport(IOException("seed $seed late"))
        val head = SpoolHead(length.toLong(), "\"late\"", acceptsRanges = true)
        issued.forEach { id ->
            listOf<(SpoolState) -> SpoolState>(
                { it.head(id, head) },
                { it.commit(id) },
                { it.endOfStream(id, now) },
                { it.rangeRefused(id) },
                { it.rangeThrottled(id, now) },
                { it.refuseRanges(id) },
                { it.fallBack(id) },
                { it.attemptFailed(id, cause, now, throttled = true) },
                { it.fail(id, cause) },
                { it.release(id) },
            ).forEach { event ->
                state = event(state)
                verify()
            }
        }
    }

    private fun release(worker: Worker) {
        state = state.release(worker.claimId)
        worker.released = true
        if (worker.pending == null) workers -= worker
    }

    private fun finish(worker: Worker, answer: (SpoolState) -> SpoolState) {
        state = answer(state).release(worker.claimId)
        workers -= worker
    }

    private fun act(worker: Worker, reply: Reply) {
        val pending = worker.pending
        when {
            pending != null -> flush(worker, pending)
            worker.released -> workers -= worker
            worker.version == null -> answer(worker, reply)
            else -> read(worker)
        }
    }

    private fun answer(worker: Worker, reply: Reply) {
        val id = worker.claimId
        if (state.pausedUntil != null || state.claims.none { it.id == id }) return finish(worker) { it }
        if (!worker.sequential) {
            when {
                versions[worker.transferId] != serverVersion -> finish(worker) { it.fallBack(id) }
                reply == Reply.Ignored -> finish(worker) { it.refuseRanges(id) }
                reply == Reply.Unavailable -> finish(worker) { it.rangeRefused(id) }
                reply == Reply.Throttled -> finish(worker) { it.rangeThrottled(id, now) }
                else -> worker.version = serverVersion
            }
            return
        }
        when (reply) {
            Reply.Throttled -> return finish(worker) { it.attemptFailed(id, SpoolFailure.Http(HTTP_THROTTLED), now, throttled = true) }
            Reply.Unavailable -> return finish(worker) { it.attemptFailed(id, SpoolFailure.Http(HTTP_UNAVAILABLE), now) }
            else -> Unit
        }
        val validator = if (kind == NO_VALIDATOR) null else "\"v$serverVersion\""
        val head = SpoolHead(if (kind == NO_LENGTH) null else length.toLong(), validator, kind != NO_RANGES, multiplexed = kind == MULTIPLEXED)
        val fresh = state.head == null
        state = state.head(id, head)
        if (fresh || state.transferId != worker.transferId) versions[state.transferId] = serverVersion
        worker.transferId = state.transferId
        worker.version = serverVersion
    }

    private fun read(worker: Worker) {
        val claim = state.claims.firstOrNull { it.id == worker.claimId }
        if (claim == null) {
            workers -= worker
            return
        }
        if (worker.sequential && claim.reserved >= length) {
            state = state.endOfStream(worker.claimId, now)
            workers -= worker
            return
        }
        val remaining = if (worker.sequential) length - claim.reserved else Long.MAX_VALUE
        val (next, grant) = state.grant(worker.claimId, minOf(random.nextLong(1, MAX_READ), remaining).toInt())
        state = next
        when (grant) {
            is SpoolGrant.Write -> worker.pending = grant
            is SpoolGrant.Skip -> Unit
            SpoolGrant.Stop -> workers -= worker
        }
    }

    private fun flush(worker: Worker, write: SpoolGrant.Write) {
        val version = checkNotNull(worker.version)
        val file = files.getOrPut(worker.transferId) { IntArray(length) { UNWRITTEN } }
        for (offset in write.offset until write.offset + write.bytes) file[offset.toInt()] = contentAt(version, offset)
        worker.pending = null
        state = state.commit(worker.claimId)
        if (worker.released) workers -= worker
    }

    private fun verify() {
        val view = state.view
        if (view.transferId == seen.transferId) {
            assertTrue("seed $seed prefix shrank", view.contiguousPrefix >= seen.contiguousPrefix)
        } else {
            assertTrue("seed $seed transfer id went back", view.transferId > seen.transferId)
        }
        seen = view
        assertEquals(1, state.readers)
        val spans = state.completed
        spans.zipWithNext().forEach { (a, b) -> assertTrue("seed $seed spans touch", a.end < b.start) }
        spans.forEach { assertTrue("seed $seed span $it", it.start < it.end && it.end <= (state.totalLength ?: Long.MAX_VALUE)) }
        val busy = (spans + state.claims.map(SpoolClaim::inFlight)).filter { it.size > 0 }.sortedBy(SpoolSpan::start)
        busy.zipWithNext().forEach { (a, b) -> assertTrue("seed $seed in-flight overlap $a $b", a.end <= b.start) }
        val territories = state.claims.filterNot(SpoolClaim::sequential).map(SpoolClaim::territory).sortedBy(SpoolSpan::start)
        territories.zipWithNext().forEach { (a, b) -> assertTrue("seed $seed claims overlap $a $b", a.end <= b.start) }
        assertTrue(state.diskBytes >= (state.claims.maxOfOrNull(SpoolClaim::reserved) ?: 0L))
        spans.forEach(::assertWritten)
        if (state.outcome == SpoolOutcome.Complete) assertTrue(state.claims.isEmpty())
        if (state.head?.multiplexed == true) assertTrue("seed $seed multiplexed claims", state.claims.size <= 1)
        verifyFaults()
    }

    private fun verifyFaults() {
        outcome?.let { assertEquals("seed $seed changed its outcome", it, state.outcome) }
        outcome = state.outcome
        if (outcome == SpoolOutcome.Failed) {
            assertTrue("seed $seed failed without a cause", state.failure != null || state.restarts == policy.maxRestarts)
        }
        if (outcome == SpoolOutcome.TooLarge) assertTrue("seed $seed too large at $length bytes", length > policy.maxBytes)
        if (rangesRefused) assertTrue("seed $seed took ranges back", state.rangesRefused)
        rangesRefused = state.rangesRefused
        if (rangesRefused) assertTrue("seed $seed ranged claim after refusal", state.claims.all(SpoolClaim::sequential))
        state.pausedUntil?.let(timers::add)
    }

    private fun assertWritten(span: SpoolSpan) {
        val version = checkNotNull(versions[state.transferId]) { "seed $seed transfer without a version" }
        val file = checkNotNull(files[state.transferId]) { "seed $seed completed bytes never written" }
        for (offset in span.start until span.end) {
            assertEquals("seed $seed byte $offset", contentAt(version, offset), file[offset.toInt()])
        }
    }

    private fun contentAt(version: Int, offset: Long): Int = ((offset * 31 + version * 7_919) % 251).toInt()

    private companion object {
        const val RANDOM_STEPS = 400
        const val SETTLE_STEPS = 50
        const val DRIVE_STEPS = 100_000
        const val DRIVE_CONNECTIONS = 4
        const val MAX_VERSION_CHANGES = 4
        const val MAX_READ = 3_000L
        const val MAX_BYTES = 24_000
        const val OVERSIZE = 4_000
        const val SIZES = 8
        const val DROP_ODDS = 4
        const val LOST_ODDS = 600
        const val HTTP_THROTTLED = 429
        const val HTTP_UNAVAILABLE = 503
        val MAX_TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(400)
        val DRIVE_TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(100)
        const val UNWRITTEN = -1
        const val NO_RANGES = 1
        const val NO_VALIDATOR = 2
        const val NO_LENGTH = 3
        const val MULTIPLEXED = 4
        const val KINDS = 5
    }
}
