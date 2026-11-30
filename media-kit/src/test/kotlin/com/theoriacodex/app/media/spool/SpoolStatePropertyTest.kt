package com.theoriacodex.app.media.spool

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoolStatePropertyTest {
    @Test
    fun `seeded random interleavings never expose a hole or a second version, never shrink a transfer's prefix and always finish (ADR 0232)`() {
        repeat(SEEDS) { seed -> SpoolSimulation(seed).run() }
    }

    private companion object {
        const val SEEDS = 400
    }
}

private class SpoolSimulation(private val seed: Int) {
    private val random = Random(seed)
    private val policy = SpoolPolicy(maxBytes = 1L shl 20, firstChunk = 64, maxChunk = 1_024)
    private val length = random.nextInt(1, 20_000)
    private val kind = random.nextInt(KINDS)
    private var serverVersion = 1
    private var versionChanges = 0
    private val versions = mutableMapOf<Long, Int>()
    private val files = mutableMapOf<Long, IntArray>()
    private val workers = mutableListOf<Worker>()
    private var state = SpoolState.start(policy).attach()
    private var seen = state.view

    private class Worker(val claimId: Long, var transferId: Long, val sequential: Boolean) {
        var version: Int? = null
        var pending: SpoolGrant.Write? = null
        var released = false
    }

    fun run() {
        repeat(RANDOM_STEPS) { if (state.outcome == null) randomStep() }
        var steps = 0
        while (state.outcome == null) {
            check(++steps < DRIVE_STEPS) { "seed $seed did not finish" }
            driveStep()
        }
        val outcome = state.outcome
        assertTrue("seed $seed ended $outcome", outcome == SpoolOutcome.Complete ||
            (outcome == SpoolOutcome.Failed && state.restarts == policy.maxRestarts))
        if (outcome == SpoolOutcome.Complete) {
            assertEquals("seed $seed", length.toLong(), state.contiguousPrefix)
            assertWritten(SpoolSpan(0, length.toLong()))
        }
    }

    private fun randomStep() {
        when (random.nextInt(10)) {
            0, 1 -> claim(random.nextInt(1, 5))
            2 -> workers.randomOrNull(random)?.let(::release)
            3 -> if (versionChanges < MAX_VERSION_CHANGES && random.nextInt(4) == 0) {
                serverVersion++
                versionChanges++
            }
            else -> workers.randomOrNull(random)?.let { act(it, refuse = random.nextInt(8) == 0) }
        }
        verify()
    }

    private fun driveStep() {
        if (state.claims.size < DRIVE_CONNECTIONS) claim(DRIVE_CONNECTIONS)
        workers.toList().forEach { act(it, refuse = false) }
        verify()
    }

    private fun claim(connections: Int) {
        val (next, claim) = state.claimNext(connections)
        state = next
        if (claim != null) workers += Worker(claim.id, state.transferId, claim.sequential)
    }

    private fun release(worker: Worker) {
        state = state.release(worker.claimId)
        worker.released = true
        if (worker.pending == null) workers -= worker
    }

    private fun act(worker: Worker, refuse: Boolean) {
        val pending = worker.pending
        when {
            pending != null -> flush(worker, pending)
            worker.released -> workers -= worker
            worker.version == null -> answer(worker, refuse)
            else -> read(worker)
        }
    }

    private fun answer(worker: Worker, refuse: Boolean) {
        if (worker.sequential) {
            if (state.claims.none { it.id == worker.claimId }) {
                workers -= worker
                return
            }
            val validator = if (kind == NO_VALIDATOR) null else "\"v$serverVersion\""
            val head = SpoolHead(if (kind == NO_LENGTH) null else length.toLong(), validator, kind != NO_RANGES, multiplexed = kind == MULTIPLEXED)
            val fresh = state.head == null
            state = state.head(worker.claimId, head)
            if (fresh || state.transferId != worker.transferId) versions[state.transferId] = serverVersion
            worker.transferId = state.transferId
            worker.version = serverVersion
            return
        }
        when {
            versions[worker.transferId] != serverVersion -> {
                state = state.fallBack(worker.claimId)
                workers -= worker
            }
            refuse -> {
                state = state.refuseRanges(worker.claimId)
                workers -= worker
            }
            else -> worker.version = serverVersion
        }
    }

    private fun read(worker: Worker) {
        val claim = state.claims.firstOrNull { it.id == worker.claimId }
        if (claim == null) {
            workers -= worker
            return
        }
        if (worker.sequential && claim.reserved >= length) {
            state = state.endOfStream(worker.claimId)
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
        const val DRIVE_STEPS = 100_000
        const val DRIVE_CONNECTIONS = 4
        const val MAX_VERSION_CHANGES = 4
        const val MAX_READ = 3_000L
        const val UNWRITTEN = -1
        const val NO_RANGES = 1
        const val NO_VALIDATOR = 2
        const val NO_LENGTH = 3
        const val MULTIPLEXED = 4
        const val KINDS = 5
    }
}
