package com.theoriacodex.app.media.admission

import com.theoriacodex.app.media.admission.AdmissionRole.ACTIVE
import com.theoriacodex.app.media.admission.AdmissionRole.DISTANT_PREFETCH
import com.theoriacodex.app.media.admission.AdmissionRole.NEXT_SWIPE
import com.theoriacodex.app.media.admission.AdmissionRole.VISIBLE_CARD
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaAdmissionTest {
    @Test
    fun `waiting steps go by role, first come first served within a role, and on-screen steps never wait (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(leases = backgroundScope, turns = 1))
        steps.start("held", NEXT_SWIPE)
        steps.start("distant-1", DISTANT_PREFETCH)
        steps.start("next-1", NEXT_SWIPE)
        steps.start("distant-2", DISTANT_PREFETCH)
        steps.start("next-2", NEXT_SWIPE)
        steps.start("card", VISIBLE_CARD)
        steps.start("open-page", ACTIVE)
        runCurrent()
        assertEquals(listOf("held", "card", "open-page"), steps.started)

        steps.finishInTurn("held", "next-1", "next-2", "distant-1", "distant-2")
        assertEquals(listOf("held", "card", "open-page", "next-1", "next-2", "distant-1", "distant-2"), steps.started)
    }

    @Test
    fun `a role change while waiting re-orders the queue in place, and a waiter promoted on screen starts at once (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(leases = backgroundScope, turns = 1))
        steps.start("held", NEXT_SWIPE)
        val demoted = steps.start("demoted", NEXT_SWIPE)
        val promoted = steps.start("promoted", DISTANT_PREFETCH)
        val opened = steps.start("opened", DISTANT_PREFETCH)
        runCurrent()

        demoted.role = DISTANT_PREFETCH
        promoted.role = NEXT_SWIPE
        steps.finish("held")
        runCurrent()
        assertEquals(listOf("held", "promoted"), steps.started)

        opened.role = ACTIVE
        runCurrent()
        assertEquals(listOf("held", "promoted", "opened"), steps.started)
        steps.finishInTurn("promoted", "demoted")
        assertEquals(listOf("held", "promoted", "opened", "demoted"), steps.started)
    }

    @Test
    fun `a shared transfer waits at its highest open consumer's role (ADR 0234)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 1)
        val steps = Steps(this, admission)
        steps.start("held", NEXT_SWIPE)
        steps.start("other", NEXT_SWIPE)
        val shared = admission.transfer()
        val prefetch = shared.join(DISTANT_PREFETCH)
        steps.start("shared", shared)
        runCurrent()

        val reader = shared.join(NEXT_SWIPE)
        assertEquals(NEXT_SWIPE, shared.role)
        reader.close()
        assertEquals(DISTANT_PREFETCH, shared.role)
        shared.join(NEXT_SWIPE)
        prefetch.close()
        val page = shared.join(ACTIVE)
        runCurrent()
        assertEquals(listOf("held", "shared"), steps.started)

        page.close()
        assertEquals(NEXT_SWIPE, shared.role)
        steps.finishInTurn("held")
        assertEquals(listOf("held", "shared"), steps.started)
        steps.finishInTurn("shared")
        assertEquals(listOf("held", "shared", "other"), steps.started)
    }

    @Test
    fun `a waiter is overtaken by at most three later steps, and later low-priority steps never pass a waiting higher one (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(leases = backgroundScope, turns = 1))
        steps.start("held", NEXT_SWIPE)
        steps.start("distant-1", DISTANT_PREFETCH)
        (1..4).forEach { index -> steps.start("next-$index", NEXT_SWIPE) }
        steps.start("distant-2", DISTANT_PREFETCH)
        runCurrent()

        steps.finishInTurn("held", "next-1", "next-2", "next-3", "distant-1", "next-4")
        assertEquals(listOf("held", "next-1", "next-2", "next-3", "distant-1", "next-4", "distant-2"), steps.started)
    }

    @Test
    fun `under a steady stream of higher-priority steps a waiter behind two others starts within three leases (ADR 0234)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 2, maxBypasses = 3, stepLeaseMs = LEASE_MS)
        nextSwipeStream(admission)
        nextSwipeStream(admission)
        runCurrent()

        assertEquals(3 * LEASE_MS, distantStartTime(admission, 3 * LEASE_MS))
    }

    @Test
    fun `with three slow steps past their lease one turn turns over, and a waiter behind one other starts within five leases (ADR 0234)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, stepLeaseMs = LEASE_MS)
        val steps = Steps(this, admission)
        (1..3).forEach { index -> steps.start("slow-$index", DISTANT_PREFETCH) }
        advanceTimeBy(2 * LEASE_MS)
        runCurrent()
        assertEquals(3, steps.started.size)
        val streamStart = currentTime
        nextSwipeStream(admission)
        runCurrent()

        assertEquals(streamStart + 5 * LEASE_MS, distantStartTime(admission, 5 * LEASE_MS))
    }

    @Test
    fun `changes inside a batch all apply before the next grant (ADR 0234)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 1)
        val steps = Steps(this, admission)
        val opened = steps.start("opened", NEXT_SWIPE)
        steps.start("older", DISTANT_PREFETCH)
        val adjacent = steps.start("adjacent", DISTANT_PREFETCH)
        runCurrent()

        admission.batch {
            opened.role = ACTIVE
            adjacent.role = NEXT_SWIPE
        }
        runCurrent()
        assertEquals(listOf("opened", "adjacent"), steps.started)
    }

    @Test
    fun `a transfer whose consumers have all left gets no turn (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(leases = backgroundScope, turns = 1))
        steps.start("held", NEXT_SWIPE)
        val orphan = steps.start("orphan", NEXT_SWIPE)
        steps.start("wanted", DISTANT_PREFETCH)
        runCurrent()

        orphan.close()
        steps.finishInTurn("held")
        assertEquals(listOf("held", "wanted"), steps.started)
    }

    @Test
    fun `a transfer's one reserved place is ranked from the moment it is reserved, its next step takes it, and its last consumer leaving gives it up (ADR 0234)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 1)
        val steps = Steps(this, admission)
        steps.start("held", NEXT_SWIPE)
        runCurrent()
        val reserving = admission.transfer()
        reserving.join(NEXT_SWIPE)
        val reservation = reserving.reserve()
        assertNull(reserving.reserve())
        steps.start("later", NEXT_SWIPE)
        val leaving = admission.transfer()
        val gone = leaving.join(NEXT_SWIPE)
        leaving.reserve()
        steps.start("distant", DISTANT_PREFETCH)
        runCurrent()

        steps.finishInTurn("held")
        assertEquals(listOf("held"), steps.started)
        steps.start("reserved", reserving, reservation)
        runCurrent()
        assertEquals(listOf("held", "reserved"), steps.started)

        gone.close()
        steps.finishInTurn("reserved", "later", "distant")
        assertEquals(listOf("held", "reserved", "later", "distant"), steps.started)
    }

    @Test
    fun `a reservation can be cancelled only through the token that made it, never once its step took it and the transfer reserved again (ADR 0234)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 1)
        val steps = Steps(this, admission)
        val transfer = admission.transfer().apply { join(NEXT_SWIPE) }
        val first = checkNotNull(transfer.reserve())
        assertNull(transfer.reserve())
        steps.start("first", transfer, first)
        runCurrent()
        steps.finishInTurn("first")
        val second = checkNotNull(transfer.reserve())
        first.cancel()
        steps.start("other", DISTANT_PREFETCH)
        runCurrent()
        assertEquals(listOf("first"), steps.started)
        second.cancel()
        runCurrent()
        assertEquals(listOf("first", "other"), steps.started)
    }

    @Test
    fun `a cancelled caller never runs its step, even when granted at once or promoted on screen before it resumes (ADR 0234)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 1)
        val steps = Steps(this, admission)
        var ran = false
        backgroundScope.launch {
            coroutineContext.job.cancel()
            admission.transfer().also { it.join(NEXT_SWIPE) }.withTurn { ran = true }
        }
        runCurrent()
        assertEquals(false, ran)

        steps.start("held", NEXT_SWIPE)
        val promoted = steps.start("promoted", DISTANT_PREFETCH)
        runCurrent()
        promoted.role = ACTIVE
        steps.jobs.getValue("promoted").cancel()
        runCurrent()
        promoted.role = DISTANT_PREFETCH
        steps.finishInTurn("held")
        steps.start("after", DISTANT_PREFETCH)
        runCurrent()
        assertEquals(listOf("held", "after"), steps.started)
    }

    @Test
    fun `a step that moves off screen keeps running over the in-flight cap and new speculative steps wait for room (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(leases = backgroundScope, stepLeaseMs = LEASE_MS))
        val page = steps.start("page", ACTIVE)
        (1..4).forEach { index -> steps.start("slow-$index", DISTANT_PREFETCH) }
        advanceTimeBy(2 * LEASE_MS)
        runCurrent()
        assertEquals(5, steps.started.size)

        page.role = NEXT_SWIPE
        steps.start("image", NEXT_SWIPE)
        steps.finishInTurn("slow-1")
        assertEquals(5, steps.started.size)
        steps.finishInTurn("slow-2")
        assertEquals("image", steps.started.last())
    }

    private fun TestScope.nextSwipeStream(admission: MediaAdmission): Job = backgroundScope.launch {
        admission.transfer().also { it.join(NEXT_SWIPE) }.withTurn {
            nextSwipeStream(admission)
            delay(LEASE_MS)
        }
    }

    private fun TestScope.distantStartTime(admission: MediaAdmission, withinMs: Long): Long {
        var startedAt = -1L
        backgroundScope.launch {
            admission.transfer().also { it.join(DISTANT_PREFETCH) }.withTurn { startedAt = currentTime }
        }
        advanceTimeBy(withinMs + 1)
        return startedAt
    }

    @Test
    fun `a slow step stops holding its turn after one lease, up to four speculative steps in flight (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(leases = backgroundScope, stepLeaseMs = LEASE_MS))
        steps.start("slow-gif-1", NEXT_SWIPE)
        steps.start("slow-gif-2", DISTANT_PREFETCH)
        steps.start("video", NEXT_SWIPE)
        advanceTimeBy(LEASE_MS - 1)
        assertEquals(listOf("slow-gif-1", "slow-gif-2"), steps.started)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("slow-gif-1", "slow-gif-2", "video"), steps.started)

        steps.start("slow-gif-3", DISTANT_PREFETCH)
        advanceTimeBy(LEASE_MS)
        runCurrent()
        steps.start("image", NEXT_SWIPE)
        advanceTimeBy(10 * LEASE_MS)
        assertEquals(listOf("slow-gif-1", "slow-gif-2", "video", "slow-gif-3"), steps.started)
        steps.finish("slow-gif-1")
        runCurrent()
        assertEquals("image", steps.started.last())
    }

    @Test
    fun `a reservation granted before its step comes holds its turn for one lease from the grant, then a waiting step starts (ADR 0234, 0339)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 1, stepLeaseMs = LEASE_MS)
        val reserved = admission.transfer().also { it.join(DISTANT_PREFETCH) }
        val reservation = checkNotNull(reserved.reserve())
        val steps = Steps(this, admission)
        steps.start("waiting", DISTANT_PREFETCH)
        advanceTimeBy(LEASE_MS - 1)
        assertEquals(emptyList<String>(), steps.started)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("waiting"), steps.started)

        steps.start("reserved", reserved, reservation)
        runCurrent()
        assertEquals(listOf("waiting", "reserved"), steps.started)
    }

    @Test
    fun `cancelling a step while it waits, while it holds a turn, or as its turn is granted releases the turn (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(leases = backgroundScope, turns = 1))
        steps.start("held", NEXT_SWIPE)
        steps.start("waiting", NEXT_SWIPE)
        steps.start("after", DISTANT_PREFETCH)
        runCurrent()

        steps.jobs.getValue("waiting").cancel()
        steps.jobs.getValue("held").cancel()
        runCurrent()
        assertEquals(listOf("held", "after"), steps.started)

        steps.start("granted-then-cancelled", NEXT_SWIPE)
        steps.start("last", DISTANT_PREFETCH)
        runCurrent()
        steps.gate("after").complete(Unit)
        steps.jobs.getValue("granted-then-cancelled").cancel()
        runCurrent()
        assertEquals(listOf("held", "after", "last"), steps.started)
    }

    @Test
    fun `an abandoned transfer gives back the turns its cancelled steps still hold, harmlessly when asked twice, and never a live step's turn (ADR 0234, 0236)`() = runTest {
        val admission = MediaAdmission(leases = backgroundScope, turns = 1, maxSpeculativeInFlight = 1)
        val steps = Steps(this, admission)
        val abandoned = admission.transfer().apply { join(NEXT_SWIPE) }
        val unblock = CompletableDeferred<Unit>()
        val blocked = backgroundScope.launch {
            abandoned.withTurn {
                steps.started += "blocked"
                withContext(NonCancellable) { unblock.await() }
            }
        }
        steps.start("waiting", DISTANT_PREFETCH)
        runCurrent()
        blocked.cancel()
        runCurrent()
        assertEquals("the cancelled step still held its turn", listOf("blocked"), steps.started)

        abandoned.releaseAbandoned()
        runCurrent()
        assertEquals(listOf("blocked", "waiting"), steps.started)

        abandoned.releaseAbandoned()
        steps.start("queued", DISTANT_PREFETCH)
        runCurrent()
        assertEquals(listOf("blocked", "waiting"), steps.started)

        steps.start("live", abandoned)
        steps.finish("waiting")
        runCurrent()
        abandoned.releaseAbandoned()
        unblock.complete(Unit)
        runCurrent()
        assertEquals(listOf("blocked", "waiting", "live"), steps.started)
        steps.finish("live")
        runCurrent()
        assertEquals(listOf("blocked", "waiting", "live", "queued"), steps.started)
    }

    private class Steps(private val test: TestScope, private val admission: MediaAdmission) {
        val started = mutableListOf<String>()
        val jobs = mutableMapOf<String, Job>()
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        fun gate(name: String) = gates.getOrPut(name) { CompletableDeferred() }

        fun start(name: String, role: AdmissionRole): AdmissionConsumer =
            admission.transfer().let { transfer -> transfer.join(role).also { start(name, transfer) } }

        fun start(name: String, transfer: AdmissionTransfer, reservation: AdmissionReservation? = null) {
            jobs[name] = test.backgroundScope.launch {
                transfer.withTurn(reservation) {
                    started += name
                    gate(name).await()
                }
            }
        }

        fun finish(name: String) = gate(name).complete(Unit)

        fun finishInTurn(vararg names: String) = names.forEach { name ->
            finish(name)
            test.runCurrent()
        }
    }
}

private const val LEASE_MS = 4_000L
