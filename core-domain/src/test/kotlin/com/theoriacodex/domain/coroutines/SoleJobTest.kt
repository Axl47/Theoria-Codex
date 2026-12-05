package com.theoriacodex.domain.coroutines

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SoleJobTest {
    @Test fun `a launch from inside the running job before it first suspends starts nothing (ADR 0135)`() = runTest {
        val sole = SoleJob(CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        fun request() {
            sole.launchIfIdle {
                runs += 1
                request()
                gate.await()
            }
        }

        request()
        assertEquals(1, runs)
        assertTrue(sole.isBusy)

        gate.complete(Unit)
        assertFalse(sole.isBusy)
        request()
        assertEquals(2, runs)
    }

    @Test fun `a cancelled job leaves room for the next launch`() = runTest {
        val parent = SupervisorJob(coroutineContext.job)
        val sole = SoleJob(CoroutineScope(coroutineContext + parent + UnconfinedTestDispatcher(testScheduler)))
        var runs = 0
        sole.launchIfIdle {
            runs += 1
            awaitCancellation()
        }
        sole.launchIfIdle { runs += 1 }
        assertEquals(1, runs)

        parent.cancelChildren()
        assertFalse(sole.isBusy)
        sole.launchIfIdle { runs += 1 }
        assertEquals(2, runs)
        parent.cancel()
    }

    @Test fun `a replacing launch from inside the running job before it first suspends cancels that job, and only the newest finishes (ADR 0241)`() = runTest {
        val sole = SoleJob(CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler)))
        val gate = CompletableDeferred<Unit>()
        val finished = mutableListOf<Int>()
        var runs = 0
        fun request() {
            sole.launchReplacing {
                val run = ++runs
                if (run == 1) request()
                gate.await()
                finished += run
            }
        }

        request()
        assertEquals(2, runs)
        assertTrue(sole.isBusy)

        gate.complete(Unit)
        assertEquals(listOf(2), finished)
        assertFalse(sole.isBusy)
    }

    @Test fun `a replacing launch cancels the job before it before its own body runs`() = runTest {
        val parent = SupervisorJob(coroutineContext.job)
        val sole = SoleJob(CoroutineScope(coroutineContext + parent + StandardTestDispatcher(testScheduler)))
        var first: Job? = null
        var firstCancelledWhenSecondRan: Boolean? = null
        sole.launchReplacing {
            first = coroutineContext.job
            awaitCancellation()
        }
        runCurrent()

        sole.launchReplacing { firstCancelledWhenSecondRan = first?.isCancelled }
        assertTrue(first?.isCancelled == true)
        runCurrent()

        assertEquals(true, firstCancelledWhenSecondRan)
        assertFalse(sole.isBusy)
        parent.cancel()
    }

    @Test fun `a replaced job that has not started yet never runs`() = runTest {
        val parent = SupervisorJob(coroutineContext.job)
        val sole = SoleJob(CoroutineScope(coroutineContext + parent + StandardTestDispatcher(testScheduler)))
        val ran = mutableListOf<Int>()
        sole.launchReplacing { ran += 1 }
        sole.launchReplacing { ran += 2 }
        runCurrent()

        assertEquals(listOf(2), ran)
        parent.cancel()
    }

    @Test fun `the replacing slot is free again once its job completes, fails or is cancelled`() = runTest {
        val parent = SupervisorJob(coroutineContext.job)
        val ignoreFailure = CoroutineExceptionHandler { _, _ -> }
        val sole = SoleJob(CoroutineScope(coroutineContext + parent + ignoreFailure + UnconfinedTestDispatcher(testScheduler)))
        val gate = CompletableDeferred<Unit>()

        sole.launchReplacing { gate.await() }
        assertTrue(sole.isBusy)
        gate.complete(Unit)
        assertFalse(sole.isBusy)

        sole.launchReplacing { throw IOException("failed") }
        assertFalse(sole.isBusy)

        sole.launchReplacing { awaitCancellation() }
        assertTrue(sole.isBusy)
        sole.cancel()
        assertFalse(sole.isBusy)

        var ran = false
        sole.launchIfIdle { ran = true }
        assertTrue(ran)
        parent.cancel()
    }

    @Test fun `an undispatched recorded launch records its job before its body runs, in place (ADR 0241)`() = runTest {
        val scope = CoroutineScope(coroutineContext + StandardTestDispatcher(testScheduler))
        var recorded: Job? = null
        var seen: Job? = null

        val job = scope.launchRecorded(record = { recorded = it }, undispatched = true) { seen = recorded }

        assertSame(job, recorded)
        assertSame(job, seen)
        assertTrue(job.isCompleted)
    }

    @Test fun `a dispatched recorded launch records its job before starting it`() = runTest {
        val scope = CoroutineScope(coroutineContext + StandardTestDispatcher(testScheduler))
        var recorded: Job? = null
        var seen: Job? = null

        val job = scope.launchRecorded(record = { recorded = it }) { seen = recorded }

        assertSame(job, recorded)
        assertNull(seen)
        runCurrent()
        assertSame(job, seen)
    }
}
