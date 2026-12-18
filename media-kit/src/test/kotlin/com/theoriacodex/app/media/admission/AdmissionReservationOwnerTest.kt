package com.theoriacodex.app.media.admission

import com.theoriacodex.app.media.admission.AdmissionRole.DISTANT_PREFETCH
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AdmissionReservationOwnerTest {
    @Test
    fun `seeded hand-offs, cancellations, holds, grants and late steps never take or drop another download's reservation, and a reopen after its opener or download was cancelled always reserves its place (ADR 0234, 0318)`() {
        repeat(SEEDS) { seed -> runTest { Scenario(this, Random(seed), seed).run() } }
    }

    private class Driver(val name: String, val reservation: AdmissionReservation?, val job: Job) {
        var reservedPlace = reservation != null
        var steps = 0
    }

    private class Scenario(private val test: TestScope, private val random: Random, private val seed: Int) {
        private val admission = MediaAdmission(turns = 1, maxSpeculativeInFlight = 1)
        private val key = admission.transfer()
        private val queue = mutableListOf<String>()
        private var occupant: String? = null
        private val expected = mutableListOf<String>()
        private val started = mutableListOf<String>()
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        private val ended = mutableListOf<Driver>()
        private var current: Driver? = null
        private var names = 0
        private var operation = 0

        fun run() {
            key.join(DISTANT_PREFETCH)
            other()
            settle()
            repeat(OPERATIONS) { index ->
                operation = index
                when (random.nextInt(KINDS)) {
                    OPEN -> open()
                    STEP -> current?.let(::step)
                    LATE_STEP -> ended.randomOrNull(random)?.let(::lateStep)
                    HOLD -> (ended + listOfNotNull(current)).randomOrNull(random)?.let(::hold)
                    LEAVE -> current?.let(::leave)
                    OTHER -> other()
                    FINISH -> finish()
                    JOIN -> current?.let { join() }
                    else -> Unit
                }
                settle()
            }
        }

        private fun open() {
            if (current != null) return
            val opener = test.backgroundScope.launch { awaitCancellation() }
            val reservation = key.reserve(opener)
            assertNotNull(where("a reopen found no place to reserve"), reservation)
            val name = "driver${names++}"
            queue += name + RESERVED
            if (random.nextBoolean()) {
                opener.cancel()
                val reopen = key.reserve(test.backgroundScope.launch { awaitCancellation() })
                assertNotNull(where("a reopen after a cancelled opener found no place to reserve"), reopen)
                reservation?.cancel()
                remove(name + RESERVED)
                reopen?.cancel()
                return
            }
            val claimed = key.claimReservation()
            val driver = Driver(name, claimed, test.backgroundScope.launch { awaitCancellation() })
            claimed?.bind(driver.job)
            if (random.nextBoolean()) reservation?.cancel()
            opener.cancel()
            current = driver
        }

        private fun step(driver: Driver) {
            val name = "${driver.name}-step${driver.steps++}"
            test.backgroundScope.launch(driver.job) { key.withTurn(driver.reservation) { record(name) } }
            val place = driver.name + RESERVED
            when {
                !driver.reservedPlace -> queue += name
                occupant == place -> occupant = name.also { expected += it }
                else -> queue[queue.indexOf(place)] = name
            }
            driver.reservedPlace = false
        }

        private fun lateStep(driver: Driver) {
            val name = "late${names++}"
            val late = test.backgroundScope.launch { key.withTurn(driver.reservation) { record(name) } }
            queue += name
            settle()
            late.cancel()
            remove(name)
        }

        private fun hold(driver: Driver) {
            driver.reservation?.cancel()
            if (driver.reservedPlace) remove(driver.name + RESERVED)
            driver.reservedPlace = false
        }

        private fun leave(driver: Driver) {
            driver.job.cancel()
            val released = random.nextBoolean()
            if (released) key.releaseAbandoned()
            queue.toList().filter { it.startsWith(driver.name + "-") || it == driver.name + RESERVED }.forEach(::remove)
            occupant?.takeIf { it.startsWith(driver.name + "-") || it == driver.name + RESERVED }?.let(::remove)
            driver.reservedPlace = false
            ended += driver
            current = null
            if (released) {
                grantInModel()
                assertEquals(where("the abandoned download left steps queued"), queue.size, admission.waitingSteps)
            } else {
                open()
            }
        }

        private fun join() {
            key.reserve(test.backgroundScope.launch { awaitCancellation() })?.cancel()
        }

        private fun other() {
            val name = "other${names++}"
            val transfer = admission.transfer().apply { join(DISTANT_PREFETCH) }
            test.backgroundScope.launch { transfer.withTurn { record(name) } }
            queue += name
        }

        private fun finish() {
            val running = occupant?.takeIf { it in started } ?: return
            gate(running).complete(Unit)
            occupant = null
        }

        private fun remove(name: String) {
            if (occupant == name) occupant = null else queue.remove(name)
        }

        private fun grantInModel() {
            while (occupant == null && queue.isNotEmpty()) {
                val next = queue.removeAt(0)
                occupant = next
                if (!next.endsWith(RESERVED)) expected += next
            }
        }

        private fun settle() {
            test.runCurrent()
            grantInModel()
            test.runCurrent()
            assertEquals(where("grant order"), expected, started)
            assertEquals(where("queued steps"), queue.size, admission.waitingSteps)
            val driver = current ?: return
            if (driver.reservedPlace) assertSame(where("${driver.name} lost its reservation"), driver.reservation, key.reservation)
        }

        private suspend fun record(name: String) {
            started += name
            gate(name).await()
        }

        private fun gate(name: String) = gates.getOrPut(name) { CompletableDeferred() }

        private fun where(what: String) = "seed $seed, op $operation: $what"
    }

    private companion object {
        const val SEEDS = 300
        const val OPERATIONS = 60
        const val KINDS = 8
        const val OPEN = 0
        const val STEP = 1
        const val LATE_STEP = 2
        const val HOLD = 3
        const val LEAVE = 4
        const val OTHER = 5
        const val FINISH = 6
        const val JOIN = 7
        const val RESERVED = "-reserved"
    }
}
