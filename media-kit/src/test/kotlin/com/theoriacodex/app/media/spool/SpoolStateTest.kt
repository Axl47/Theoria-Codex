package com.theoriacodex.app.media.spool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoolStateTest {
    @Test
    fun `promotion joins the running stream, extra ranges grow ahead of it, it stops at their territory and the prefix waits for every hole (ADR 0232)`() {
        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        assertNull(state.claimNext(1).second)

        val ranges = (1..3).map { state.claimed(4).also { state = it.first }.second }
        assertEquals(listOf(SpoolSpan(400, 500), SpoolSpan(500, 700), SpoolSpan(700, 1_100)), ranges.map { SpoolSpan(it.start, it.end!!) })
        assertNull(state.claimNext(4).second)
        assertTrue(state.claims.any { it.id == stream.id })

        state = state.written(ranges[2], 400)
        assertEquals(300L, state.contiguousPrefix)
        val (limited, grant) = state.grant(stream.id, 500)
        assertEquals(SpoolGrant.Write(300, 100), grant)
        state = limited.commit(stream.id)
        assertEquals(400L, state.contiguousPrefix)
        val (stopped, stop) = state.grant(stream.id, 500)
        assertEquals(SpoolGrant.Stop, stop)
        assertFalse(stopped.claims.any { it.id == stream.id })

        state = stopped.written(ranges[0], 100)
        assertEquals(500L, state.contiguousPrefix)
        state = state.written(ranges[1], 200)
        assertEquals(1_100L, state.contiguousPrefix)
        assertEquals(listOf(SpoolSpan(0, 1_100)), state.completed)
        assertEquals(SpoolSpan(1_100, 1_500), state.claimed(4).second.let { SpoolSpan(it.start, it.end!!) })
    }

    @Test
    fun `a stream that dies, even holding an uncommitted grant, leaves its territory claimable and a range resumes at the prefix (ADR 0232)`() {
        var state = SpoolState.start(policy)
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        state = state.grant(stream.id, 50).first.release(stream.id)
        assertEquals(300L, state.contiguousPrefix)
        assertFalse(state.held)
        assertEquals(state, state.commit(stream.id))
        assertEquals(SpoolGrant.Stop, state.grant(stream.id, 10).second)

        val resumed = state.claimed(1).second
        assertEquals(SpoolSpan(300, 400), SpoolSpan(resumed.start, resumed.end!!))
        assertEquals(1L, state.transferId)
    }

    @Test
    fun `a changed version restarts under a new transfer id, old claims can no longer write and readers see the id and prefix together (ADR 0232)`() {
        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        val range = state.claimed(4).also { state = it.first }.second
        val before = state.view
        state = state.grant(range.id, 50).first

        state = state.restart()
        assertEquals(SpoolView(1, 300, 5_000, null), before)
        assertEquals(SpoolView(2, 0, null, null), state.view)
        assertEquals(1, state.readers)
        assertEquals(state, state.commit(range.id).commit(stream.id).release(range.id))
        assertEquals(SpoolGrant.Stop, state.grant(stream.id, 10).second)

        val fresh = state.claimed(1).also { state = it.first }.second
        assertTrue(fresh.sequential && fresh.id != stream.id && fresh.id != range.id)
        state = state.head(fresh.id, ranged.copy(validator = "\"v2\"")).written(fresh, 100)
        assertEquals(SpoolView(2, 100, 5_000, null), state.view)
    }

    @Test
    fun `a new answer from byte 0 with another version adopts the stream into a new transfer, and the same version continues the old one (ADR 0232)`() {
        var state = SpoolState.start(policy)
        val first = state.claimed(1).also { state = it.first }.second
        state = state.head(first.id, sequentialOnly).written(first, 300).release(first.id)

        val again = state.claimed(4).also { state = it.first }.second
        assertTrue(again.sequential && again.start == 0L)
        assertEquals(state, state.head(again.id, sequentialOnly))
        val (skipping, skip) = state.grant(again.id, 1_000)
        assertEquals(SpoolGrant.Skip(300), skip)
        assertEquals(SpoolGrant.Write(300, 1_000), skipping.grant(again.id, 1_000).second)

        val changed = state.head(again.id, sequentialOnly.copy(validator = "\"v2\""))
        assertEquals(2L, changed.transferId)
        assertEquals(0L, changed.contiguousPrefix)
        assertEquals(listOf(again.id), changed.claims.map(SpoolClaim::id))
        assertEquals("\"v2\"", changed.head?.validator)
        assertEquals(SpoolGrant.Write(0, 100), changed.grant(again.id, 100).second)
    }

    @Test
    fun `restarts end in failure past the policy's bound, and a transfer whose ranges were refused stays on one connection after restarting (ADR 0232)`() {
        var state = SpoolState.start(policy)
        repeat(policy.maxRestarts) { state = state.restart() }
        assertNull(state.outcome)
        assertEquals(1L + policy.maxRestarts, state.transferId)
        state = state.restart()
        assertEquals(SpoolOutcome.Failed, state.outcome)
        assertNull(state.claimNext(4).second)

        var refused = SpoolState.start(policy)
        val stream = refused.claimed(1).also { refused = it.first }.second
        refused = refused.head(stream.id, ranged).written(stream, 300)
        val range = refused.claimed(4).also { refused = it.first }.second
        refused = refused.refuseRanges(range.id).restart()
        val next = refused.claimed(4).also { refused = it.first }.second
        refused = refused.head(next.id, ranged)
        assertTrue(refused.rangesRefused)
        assertFalse(refused.parallelRanges)
        assertNull(refused.claimNext(4).second)
    }

    @Test
    fun `ranges refused with the same version keep the running stream, which skips bytes other claims wrote and finishes the file (ADR 0232)`() {
        var state = SpoolState.start(policy)
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged.copy(length = 1_000)).written(stream, 100)
        val early = state.claimed(4).also { state = it.first }.second
        val late = state.claimed(4).also { state = it.first }.second
        state = state.written(early, 100).refuseRanges(late.id)
        assertTrue(state.claims.any { it.id == stream.id })
        assertNull(state.claimNext(4).second)

        assertEquals(SpoolGrant.Write(100, 100), state.grant(stream.id, 500).second)
        state = state.written(stream, 100)
        val (skipped, skip) = state.grant(stream.id, 500)
        assertEquals(SpoolGrant.Skip(100), skip)
        state = skipped.written(stream, 500).written(stream, 200)
        assertEquals(SpoolOutcome.Complete, state.outcome)
        assertEquals(1_000L, state.contiguousPrefix)
        assertTrue(state.claims.isEmpty())
    }

    @Test
    fun `a host without ranges, a strong validator or a known length stays on one connection, and without a validator a dead stream starts a new transfer (ADR 0232)`() {
        listOf(ranged.copy(acceptsRanges = false), ranged.copy(validator = null), ranged.copy(length = null)).forEach { head ->
            var state = SpoolState.start(policy).attach()
            val stream = state.claimed(1).also { state = it.first }.second
            state = state.head(stream.id, head).written(stream, 300)
            assertNull(head.toString(), state.claimNext(4).second)
        }

        var state = SpoolState.start(policy)
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged.copy(validator = null)).written(stream, 300).release(stream.id)
        val restarted = state.claimed(4).also { state = it.first }.second
        assertEquals(2L, state.transferId)
        assertEquals(0, state.restarts)
        assertEquals(0L, state.contiguousPrefix)
        assertTrue(restarted.sequential)

        var unknown = SpoolState.start(policy)
        val open = unknown.claimed(1).also { unknown = it.first }.second
        unknown = unknown.head(open.id, ranged.copy(length = null)).written(open, 700).endOfStream(open.id)
        assertEquals(SpoolOutcome.Complete, unknown.outcome)
        assertEquals(700L, unknown.totalLength)
    }

    @Test
    fun `a file over the byte cap ends as too large from its declared length or from the bytes it streams (ADR 0232)`() {
        var declared = SpoolState.start(policy)
        val stream = declared.claimed(1).also { declared = it.first }.second
        declared = declared.head(stream.id, ranged.copy(length = policy.maxBytes + 1))
        assertEquals(SpoolOutcome.TooLarge, declared.outcome)
        assertTrue(declared.claims.isEmpty())

        var streamed = SpoolState.start(policy)
        val open = streamed.claimed(1).also { streamed = it.first }.second
        streamed = streamed.head(open.id, ranged.copy(length = null)).written(open, policy.maxBytes.toInt())
        val (over, stop) = streamed.grant(open.id, 1)
        assertEquals(SpoolGrant.Stop, stop)
        assertEquals(SpoolOutcome.TooLarge, over.outcome)
        assertEquals(policy.maxBytes, over.contiguousPrefix)
    }

    private fun SpoolState.claimed(connections: Int): Pair<SpoolState, SpoolClaim> =
        claimNext(connections).let { (state, claim) -> state to checkNotNull(claim) }

    private fun SpoolState.written(claim: SpoolClaim, bytes: Int): SpoolState {
        val (state, grant) = grant(claim.id, bytes)
        assertTrue(grant.toString(), grant is SpoolGrant.Write && grant.bytes == bytes)
        return state.commit(claim.id)
    }

    private companion object {
        val policy = SpoolPolicy(maxBytes = 10_000, firstChunk = 100, maxChunk = 400)
        val ranged = SpoolHead(length = 5_000, validator = "\"v1\"", acceptsRanges = true)
        val sequentialOnly = ranged.copy(acceptsRanges = false)
    }
}
