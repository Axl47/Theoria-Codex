package com.theoriacodex.app.media.admission

import com.theoriacodex.app.media.admission.AdmissionRole.ACTIVE
import com.theoriacodex.app.media.admission.AdmissionRole.DISTANT_PREFETCH
import com.theoriacodex.app.media.admission.AdmissionRole.NEXT_SWIPE
import com.theoriacodex.app.media.admission.AdmissionRole.VISIBLE_CARD
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaAdmissionTest {
    @Test
    fun `waiting steps go by role, first come first served within a role, and on-screen steps never wait (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(turns = 1))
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
        val steps = Steps(this, MediaAdmission(turns = 1))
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
        val admission = MediaAdmission(turns = 1)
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
        val steps = Steps(this, MediaAdmission(turns = 1))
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
        val admission = MediaAdmission(turns = 2, maxBypasses = 3, stepLeaseMs = LEASE_MS)
        val started = mutableListOf<String>()
        var stream = 0
        fun next(): Job = backgroundScope.launch {
            val name = "next-${stream++}"
            admission.withTurn(admission.transfer().also { it.join(NEXT_SWIPE) }) {
                started += name
                next()
                delay(LEASE_MS)
            }
        }
        next()
        next()
        runCurrent()
        var distantStartedAt = -1L
        backgroundScope.launch {
            admission.withTurn(admission.transfer().also { it.join(DISTANT_PREFETCH) }) { distantStartedAt = currentTime }
        }
        advanceTimeBy(3 * LEASE_MS + 1)

        assertEquals(3 * LEASE_MS, distantStartedAt)
    }

    @Test
    fun `a slow step stops holding its turn after one lease, up to four speculative steps in flight (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(stepLeaseMs = LEASE_MS))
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
    fun `cancelling a step while it waits, while it holds a turn, or as its turn is granted releases the turn (ADR 0234)`() = runTest {
        val steps = Steps(this, MediaAdmission(turns = 1))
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

    private class Steps(private val test: TestScope, private val admission: MediaAdmission) {
        val started = mutableListOf<String>()
        val jobs = mutableMapOf<String, Job>()
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        fun gate(name: String) = gates.getOrPut(name) { CompletableDeferred() }

        fun start(name: String, role: AdmissionRole): AdmissionConsumer =
            admission.transfer().join(role).also { consumer -> start(name, consumer.transfer) }

        fun start(name: String, transfer: AdmissionTransfer) {
            jobs[name] = test.backgroundScope.launch {
                admission.withTurn(transfer) {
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
