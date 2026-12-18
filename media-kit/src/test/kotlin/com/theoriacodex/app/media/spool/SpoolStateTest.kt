package com.theoriacodex.app.media.spool

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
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
    fun `a multiplexed host never runs two claims at once, and its dead stream resumes one range at a time from the prefix (ADR 0232)`() {
        var state = SpoolState.start(policy)
        val stream = state.claimed(4).also { state = it.first }.second
        state = state.head(stream.id, ranged.copy(multiplexed = true)).written(stream, 300)
        assertFalse(state.parallelRanges)
        assertNull(state.claimNext(4).second)

        state = state.release(stream.id)
        val resumed = state.claimed(4).also { state = it.first }.second
        assertEquals(SpoolSpan(300, 400), SpoolSpan(resumed.start, resumed.end!!))
        assertNull(state.claimNext(4).second)
        state = state.written(resumed, 100)
        val next = state.claimed(4).second
        assertEquals(SpoolSpan(400, 600), SpoolSpan(next.start, next.end!!))
        assertEquals(1L, state.transferId)
    }

    @Test
    fun `a range answer that is not the transfer's version falls back to a new sequential transfer, old claims can no longer write and readers see the id and prefix together (ADR 0232)`() {
        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        val range = state.claimed(4).also { state = it.first }.second
        val before = state.view
        state = state.grant(range.id, 50).first

        state = state.fallBack(range.id)
        assertEquals(SpoolView(1, 300, 5_000, null), before)
        assertEquals(SpoolView(2, 0, null, null), state.view)
        assertEquals(1, state.readers)
        assertEquals(1, state.restarts)
        assertEquals(state, state.fallBack(stream.id).fallBack(range.id).fail(range.id, SpoolFailure.Http(HTTP_GONE)).commit(range.id).commit(stream.id).release(range.id))
        assertEquals(SpoolGrant.Stop, state.grant(stream.id, 10).second)

        val fresh = state.claimed(1).also { state = it.first }.second
        assertTrue(fresh.sequential && fresh.id != stream.id && fresh.id != range.id)
        state = state.head(fresh.id, ranged.copy(validator = "\"v2\"")).written(fresh, 100)
        assertEquals(SpoolView(2, 100, 5_000, null), state.view)
        assertFalse(state.parallelRanges)
        assertNull(state.claimNext(4).second)
    }

    @Test
    fun `a new answer from byte 0 with another version adopts the stream into a new transfer, and the same version continues the old one (ADR 0232)`() {
        var state = SpoolState.start(policy)
        val first = state.claimed(1).also { state = it.first }.second
        state = state.head(first.id, sequentialOnly).written(first, 300).release(first.id)

        val again = state.claimed(4).also { state = it.first }.second
        assertTrue(again.sequential && again.start == 0L)
        assertThrows(IllegalStateException::class.java) { state.grant(again.id, 1_000) }
        val same = state.head(again.id, sequentialOnly)
        assertEquals(SpoolView(1, 300, 5_000, null), same.view)
        assertThrows(IllegalStateException::class.java) { same.head(again.id, sequentialOnly) }
        val (skipping, skip) = same.grant(again.id, 1_000)
        assertEquals(SpoolGrant.Skip(300), skip)
        assertEquals(SpoolGrant.Write(300, 1_000), skipping.grant(again.id, 1_000).second)

        val adopted = listOf(sequentialOnly.copy(validator = "\"v2\""), sequentialOnly.copy(length = 6_000), sequentialOnly.copy(validator = null))
        for (answer in adopted) {
            val changed = state.head(again.id, answer)
            assertEquals("$answer", 2L, changed.transferId)
            assertEquals(0L, changed.contiguousPrefix)
            assertEquals(listOf(again.id), changed.claims.map(SpoolClaim::id))
            assertEquals(answer, changed.head)
            assertEquals(SpoolGrant.Write(0, 100), changed.grant(again.id, 100).second)
        }
    }

    @Test
    fun `restarts end in failure past the policy's bound, and a transfer whose ranges were refused stays on one connection after restarting (ADR 0232)`() {
        var state = SpoolState.start(policy)
        repeat(policy.maxRestarts) { state = state.claimed(1).let { (claimed, claim) -> claimed.fallBack(claim.id) } }
        assertNull(state.outcome)
        assertEquals(1L + policy.maxRestarts, state.transferId)
        val last = state.claimed(1).also { state = it.first }.second
        state = state.fallBack(last.id)
        assertEquals(SpoolOutcome.Failed, state.outcome)
        assertNull(state.claimNext(4).second)
        assertEquals(state, state.fallBack(last.id).attach().detach())

        var refused = SpoolState.start(policy)
        val stream = refused.claimed(1).also { refused = it.first }.second
        refused = refused.head(stream.id, ranged).written(stream, 300)
        val range = refused.claimed(4).also { refused = it.first }.second
        refused = refused.refuseRanges(range.id).release(stream.id)
        val next = refused.claimed(4).also { refused = it.first }.second
        refused = refused.head(next.id, ranged.copy(validator = "\"v2\""))
        assertEquals(2L, refused.transferId)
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
    fun `a host without ranges, a strong validator or a known length stays on one connection, and a dead stream without a validator or one that ends early starts a counted new transfer (ADR 0232)`() {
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
        assertEquals(1, state.restarts)
        assertEquals(0L, state.contiguousPrefix)
        assertTrue(restarted.sequential)

        var unknown = SpoolState.start(policy)
        val open = unknown.claimed(1).also { unknown = it.first }.second
        unknown = unknown.head(open.id, ranged.copy(length = null)).written(open, 700)
        assertEquals(SpoolOutcome.Complete, unknown.endOfStream(open.id, NOW).outcome)
        assertEquals(700L, unknown.endOfStream(open.id, NOW).totalLength)

        unknown = unknown.release(open.id)
        val shorter = unknown.claimed(1).also { unknown = it.first }.second
        assertThrows(IllegalStateException::class.java) { unknown.endOfStream(shorter.id, NOW) }
        unknown = unknown.head(shorter.id, ranged.copy(length = null))
        assertEquals(1L, unknown.transferId)
        val (skipped, skip) = unknown.grant(shorter.id, 400)
        assertEquals(SpoolGrant.Skip(400), skip)
        unknown = skipped.endOfStream(shorter.id, NOW)
        assertEquals(SpoolView(2, 0, null, null), unknown.view)
        assertEquals(1, unknown.restarts)
    }

    @Test
    fun `a file over the byte cap ends as too large from its declared length or from the bytes it streams, and an empty file completes at once (ADR 0232)`() {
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

        var empty = SpoolState.start(policy)
        val nothing = empty.claimed(1).also { empty = it.first }.second
        empty = empty.head(nothing.id, ranged.copy(length = 0))
        assertEquals(SpoolView(1, 0, 0, SpoolOutcome.Complete), empty.view)
        assertTrue(empty.claims.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { SpoolHead(-1, null, acceptsRanges = false) }
        assertThrows(IllegalArgumentException::class.java) { SpoolHead(10, "W/\"v1\"", acceptsRanges = true) }
        assertEquals(SpoolView(1, 700, 700, SpoolOutcome.Complete), SpoolState.complete(700, policy).view)
        assertThrows(IllegalArgumentException::class.java) { SpoolState.complete(policy.maxBytes + 1, policy) }
    }

    @Test
    fun `a transport failure is retried at once the first time and after 500 ms then 1 s, an HTTP failure adds no pause, and a 429 after a transport pause still waits its full backoff (ADR 0233)`() {
        fun pausesAfter(cause: SpoolFailure): List<Long?> {
            var state = SpoolState.start(policy).attach()
            return (1..policy.maxFailures).map {
                val (claimed, claim) = state.claimed(1)
                val failed = claimed.attemptFailed(claim.id, cause, NOW)
                state = failed.unpaused()
                failed.pausedUntil?.let { TimeUnit.NANOSECONDS.toMillis(it - NOW) }
            }
        }
        assertEquals(listOf(null, 500L, 1_000L), pausesAfter(SpoolFailure.Transport(IOException("reset"))))
        assertEquals(listOf(null, null, null), pausesAfter(SpoolFailure.Http(HTTP_UNAVAILABLE)))

        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        val inFlight = state.claimed(4).also { state = it.first }.second
        repeat(2) { state = state.claimed(4).let { (claimed, claim) -> claimed.attemptFailed(claim.id, SpoolFailure.Transport(IOException("reset")), NOW) } }
        assertEquals(policy.retryBackoffMs, state.pausedUntil?.let { TimeUnit.NANOSECONDS.toMillis(it - NOW) })
        val throttled = state.rangeThrottled(inFlight.id, NOW)
        assertEquals(policy.backoffMs, throttled.pausedUntil?.let { TimeUnit.NANOSECONDS.toMillis(it - NOW) })
    }

    @Test
    fun `claims that fail together, already in flight when the first of them was counted, count as one try, and the next claim's failure counts again (ADR 0233)`() {
        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        val ranges = List(3) { state.claimed(4).also { state = it.first }.second }
        val reset = SpoolFailure.Transport(IOException("connection reset"))
        (ranges + stream).forEach { claim -> state = state.attemptFailed(claim.id, reset, NOW) }
        assertNull(state.outcome)
        assertNull("one blip is one try, retried at once", state.pausedUntil)

        state = state.claimed(4).let { (claimed, claim) -> claimed.attemptFailed(claim.id, reset, NOW) }
        assertEquals(policy.retryBackoffMs, state.pausedUntil?.let { TimeUnit.NANOSECONDS.toMillis(it - NOW) })
    }

    @Test
    fun `failures count only for a live claim and reset on progress, the transfer fails past the bound with its own cause, and no later failure replaces it (ADR 0232, 0233)`() {
        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        val range = state.claimed(4).also { state = it.first }.second
        state = state.fallBack(range.id)
        val stale = SpoolFailure.Http(HTTP_GONE)
        assertEquals(state, state.attemptFailed(range.id, stale, NOW).attemptFailed(stream.id, stale, NOW).fail(stream.id, stale))

        val cause = SpoolFailure.Transport(IOException("cut"))
        repeat(policy.maxFailures) { state = state.failedOnce(cause) }
        assertNull(state.outcome)
        val progress = state.claimed(1).also { state = it.first }.second
        state = state.head(progress.id, ranged).written(progress, 100).attemptFailed(progress.id, cause, NOW)
        repeat(policy.maxFailures - 1) { state = state.failedOnce(cause) }
        assertNull(state.outcome)
        state = state.failedOnce(cause)
        assertEquals(SpoolOutcome.Failed, state.outcome)
        assertSame(cause, state.failure)
        assertSame(cause, state.fail(progress.id, stale).attemptFailed(progress.id, stale, NOW).failure)
    }

    @Test
    fun `a response that ends short counts as a failed try unless the requests since the last failure brought the progress bound, so a host that drops after a few new bytes every time fails the entry, and a reopen starts a fresh count (ADR 0232, 0233, 0321)`() {
        var state = SpoolState.start(policy).attach()
        val first = state.claimed(1).also { state = it.first }.second
        state = state.head(first.id, ranged).written(first, policy.progressBytes.toInt()).endOfStream(first.id, NOW)
        repeat(policy.maxFailures - 1) {
            val claim = state.claimed(1).also { state = it.first }.second
            state = state.written(claim, 1).endOfStream(claim.id, NOW).unpaused()
        }
        assertNull(state.outcome)
        var reopened = state.detach().attach()
        val afterReopen = reopened.claimed(1).also { reopened = it.first }.second
        reopened = reopened.written(afterReopen, 1).endOfStream(afterReopen.id, NOW)
        assertNull("a reopen started from the failures before it", reopened.outcome)
        val last = state.claimed(1).also { state = it.first }.second
        state = state.written(last, 1).endOfStream(last.id, NOW)
        assertEquals(SpoolOutcome.Failed, state.outcome)
        assertTrue(state.failure is SpoolFailure.Transport)
    }

    @Test
    fun `range refusals count only for a live range claim and reset only on a range's progress, the second refuses ranges for good, and a restart keeps that with nothing claimed (ADR 0226, 0233)`() {
        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        val first = state.claimed(4).also { state = it.first }.second
        val second = state.claimed(4).also { state = it.first }.second
        state = state.rangeRefused(first.id)
        assertFalse(state.rangesRefused)
        assertEquals(listOf(stream.id, first.id, second.id), state.claims.map(SpoolClaim::id))
        state = state.release(first.id)
        assertEquals(state, state.rangeRefused(first.id))
        assertEquals(state, state.rangeThrottled(first.id, NOW))

        state = state.written(second, 100)
        val third = state.claimed(4).also { state = it.first }.second
        state = state.rangeRefused(third.id).release(third.id).written(stream, 100)
        assertFalse(state.rangesRefused)
        state = state.rangeRefused(second.id)
        assertTrue(state.rangesRefused)
        assertEquals(listOf(stream.id), state.claims.map(SpoolClaim::id))
        assertNull(state.claimNext(4).second)

        val sequential = state.release(stream.id).claimed(4).also { state = it.first }.second
        assertTrue(sequential.sequential && sequential.start == 0L && sequential.end == null)
        val restarted = state.fallBack(sequential.id)
        assertEquals(state.transferId + 1, restarted.transferId)
        assertTrue(restarted.rangesRefused && restarted.claims.isEmpty())
        val again = restarted.claimed(4).second
        assertTrue(again.sequential && again.start == 0L && again.end == null)
    }

    @Test
    fun `a counted 429 pauses new claims and hands back the ranges that hold no byte in the same step, keeping one deadline across a restart until that deadline resumes, and a counted refusal issues a range only when no other claim is held, until a range commits (ADR 0226, 0233)`() {
        var state = SpoolState.start(policy).attach()
        val stream = state.claimed(1).also { state = it.first }.second
        state = state.head(stream.id, ranged).written(stream, 300)
        val started = state.claimed(4).also { state = it.first }.second
        state = state.written(started, 50)
        val idle = state.claimed(4).also { state = it.first }.second
        val throttled = state.claimed(4).also { state = it.first }.second

        val paused = state.rangeThrottled(throttled.id, NOW)
        val until = NOW + TimeUnit.MILLISECONDS.toNanos(policy.backoffMs)
        assertEquals(until, paused.pausedUntil)
        assertEquals(listOf(stream.id, started.id), paused.claims.map(SpoolClaim::id))
        assertFalse(paused.rangesRefused)
        assertNull(paused.release(started.id).release(stream.id).claimNext(4).second)
        assertEquals(paused, paused.resumed(until - 1))
        assertEquals(until, paused.fallBack(stream.id).pausedUntil)

        val refused = paused.rangeThrottled(started.id, NOW + 1)
        assertTrue(refused.rangesRefused)
        assertEquals(until, refused.pausedUntil)
        assertEquals(listOf(stream.id), refused.claims.map(SpoolClaim::id))
        val later = paused.written(started, 25).rangeThrottled(started.id, until + 5)
        assertEquals(until + 5 + TimeUnit.MILLISECONDS.toNanos(policy.backoffMs), later.pausedUntil)
        assertFalse(later.rangesRefused)

        val resumed = paused.resumed(until)
        assertNull(resumed.pausedUntil)
        assertNull(resumed.claimNext(4).second)
        assertNull(resumed.release(started.id).claimNext(4).second)
        val probe = resumed.release(started.id).release(stream.id).claimed(4).also { assertNull(it.first.claimNext(4).second) }
        assertTrue(probe.first.written(probe.second, 50).claimNext(4).second != null)

        val unavailable = state.rangeRefused(throttled.id).release(throttled.id).release(started.id).release(idle.id).release(stream.id)
        assertEquals(1, unavailable.claimed(4).first.claims.count { !it.sequential })
        assertNull(unavailable.claimed(4).first.claimNext(4).second)
    }

    @Test
    fun `a spool transfer with any outcome drops every claim and can never restart (ADR 0238)`() {
        val (started, claim) = SpoolState.start(policy).claimed(1)
        val headed = started.head(claim.id, ranged.copy(length = 200))
        val (running, rangeClaim) = headed.claimed(4)
        val written = running.written(claim, 100)
        assertNull(written.outcome)
        assertEquals(listOf(claim.id, rangeClaim.id), written.claims.map(SpoolClaim::id))
        val (opened, unbounded) = SpoolState.start(policy).claimed(1)
        val full = opened.head(unbounded.id, ranged.copy(length = null)).written(unbounded, policy.maxBytes.toInt())
        assertNull(full.outcome)

        val ended = mapOf(
            SpoolOutcome.Complete to written.written(rangeClaim, 100),
            SpoolOutcome.TooLarge to full.grant(unbounded.id, 1).first,
            SpoolOutcome.Failed to written.fail(claim.id, SpoolFailure.Http(HTTP_GONE)),
        )

        ended.forEach { (outcome, state) ->
            assertEquals(outcome, state.outcome)
            assertTrue(state.claims.isEmpty())
            val later = listOf(claim.id, rangeClaim.id).flatMap { id ->
                listOf(
                    state.claimNext(4).first,
                    state.fallBack(id),
                    state.head(id, SpoolHead(length = 200, validator = "\"v2\"", acceptsRanges = false)),
                    state.endOfStream(id, NOW),
                    state.attemptFailed(id, SpoolFailure.Http(HTTP_GONE), NOW),
                )
            }
            assertNull(state.claimNext(4).second)
            later.forEach { assertEquals(outcome to state.transferId, it.outcome to it.transferId) }
        }
    }

    @Test
    fun `a throttled whole GET counts as a failed try and pauses new claims for the backoff, and past the bound fails with its cause (ADR 0232, 0233)`() {
        val cause = SpoolFailure.Http(HTTP_TOO_MANY_REQUESTS)
        var state = SpoolState.start(policy).attach()
        repeat(policy.maxFailures) { tried ->
            val now = NOW + tried
            val claim = state.claimed(1).also { state = it.first }.second
            state = state.attemptFailed(claim.id, cause, now, throttled = true)
            val until = now + TimeUnit.MILLISECONDS.toNanos(policy.backoffMs)
            assertEquals(until, state.pausedUntil)
            assertNull(state.outcome)
            assertNull(state.claimNext(1).second)
            state = state.resumed(until)
        }
        val last = state.claimed(1).also { state = it.first }.second
        state = state.attemptFailed(last.id, cause, NOW, throttled = true)
        assertEquals(SpoolOutcome.Failed, state.outcome)
        assertSame(cause, state.failure)
        assertNull(state.pausedUntil)
    }

    @Test
    fun `an unavailable whole GET counts as a failed try without pausing new claims (ADR 0232, 0233)`() {
        val started = SpoolState.start(policy).attach()
        val (claimed, claim) = started.claimed(1)
        val failed = claimed.attemptFailed(claim.id, SpoolFailure.Http(HTTP_UNAVAILABLE), NOW)
        assertNull(failed.pausedUntil)
        assertNull(failed.outcome)
        assertNotNull(failed.claimNext(1).second)
    }

    @Test
    fun `a claim computed before the last reader left is never recorded after the next one arrives (ADR 0308)`() {
        val entry = MutableStateFlow(SpoolState.start(policy).attach())
        val before = entry.value
        val late = before.claimNext(1).first
        entry.value = before.detach().attach()

        assertFalse(entry.compareAndSet(before, late))
    }

    private fun SpoolState.failedOnce(cause: SpoolFailure): SpoolState =
        claimed(1).let { (state, claim) -> state.attemptFailed(claim.id, cause, NOW) }.unpaused()

    private fun SpoolState.unpaused(): SpoolState = pausedUntil?.let(::resumed) ?: this

    private fun SpoolState.claimed(connections: Int): Pair<SpoolState, SpoolClaim> =
        claimNext(connections).let { (state, claim) -> state to checkNotNull(claim) }

    private fun SpoolState.written(claim: SpoolClaim, bytes: Int): SpoolState {
        val (state, grant) = grant(claim.id, bytes)
        assertTrue(grant.toString(), grant is SpoolGrant.Write && grant.bytes == bytes)
        return state.commit(claim.id)
    }

    private companion object {
        const val HTTP_GONE = 410
        const val HTTP_TOO_MANY_REQUESTS = 429
        const val HTTP_UNAVAILABLE = 503
        const val NOW = 1_000_000_000L
        val policy = SpoolPolicy(maxBytes = 10_000, firstChunk = 100, maxChunk = 400, progressBytes = 100)
        val ranged = SpoolHead(length = 5_000, validator = "\"v1\"", acceptsRanges = true)
        val sequentialOnly = ranged.copy(acceptsRanges = false)
    }
}
