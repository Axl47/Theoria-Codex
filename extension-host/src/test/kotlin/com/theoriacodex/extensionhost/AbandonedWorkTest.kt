package com.theoriacodex.extensionhost

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AbandonedWorkTest {
    @Test(timeout = 10_000)
    fun `work that never gets a worker is given up after its wait, and a worker that ignores interrupts does not hold the caller (ADR 0060)`() = runBlocking {
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        val never = CountDownLatch(1)
        val held = CountDownLatch(1)
        try {
            val stuck = abandonAfter(runMs = 100, waitMs = 1_000, workers) {
                held.countDown()
                while (never.count > 0) runCatching { never.await() }
                Unit
            }
            assertNull(stuck)
            check(held.await(5, TimeUnit.SECONDS))

            var ran = false
            val started = System.nanoTime()
            assertNull(abandonAfter(runMs = 1_000, waitMs = 200, workers) { ran = true })
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
            assertFalse(ran)
        } finally {
            never.countDown()
        }
    }

    @Test(timeout = 10_000)
    fun `only the work's own workers are interrupted, and finished work interrupts nothing (ADR 0060)`() = runBlocking {
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        val elsewhere = Dispatchers.IO.limitedParallelism(1)
        val onOtherPool = CountDownLatch(1)
        var interruptedElsewhere = false
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        try {
            assertNull(
                abandonAfter(runMs = 200, waitMs = 1_000, workers) {
                    withContext(elsewhere) {
                        onOtherPool.countDown()
                        try {
                            interruptedElsewhere = runCatching { release.await(5, TimeUnit.SECONDS) }.isFailure
                        } finally {
                            finished.countDown()
                        }
                    }
                },
            )
            check(onOtherPool.await(5, TimeUnit.SECONDS))
            release.countDown()
            check(finished.await(5, TimeUnit.SECONDS))
            assertFalse(interruptedElsewhere)

            assertEquals(7, abandonAfter(runMs = 1_000, waitMs = 1_000, workers) { 7 })
            withContext(workers.coroutineContext) { assertFalse(Thread.currentThread().isInterrupted) }
        } finally {
            release.countDown()
        }
    }

    @Test(timeout = 10_000)
    fun `the run limit counts from when the work starts, not from when the caller gets to wait (ADR 0060)`() = runBlocking {
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        val busy = CountDownLatch(1)
        workers.launch { busy.await() }
        val caller = Executors.newSingleThreadExecutor()
        try {
            val result = async(caller.asCoroutineDispatcher()) {
                abandonAfter(runMs = 600, waitMs = 5_000, workers) { Thread.sleep(900).let { "done" } }
            }
            delay(100)
            caller.execute {
                busy.countDown()
                Thread.sleep(600)
            }

            assertNull(result.await())
        } finally {
            busy.countDown()
            caller.shutdownNow()
        }
    }

    @Test(timeout = 10_000)
    fun `a late result that finished past the run limit while the caller stalled still times out (ADR 0060)`() = runBlocking {
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        val busy = CountDownLatch(1)
        val finished = CountDownLatch(1)
        workers.launch { busy.await() }
        val caller = Executors.newSingleThreadExecutor()
        try {
            val result = async(caller.asCoroutineDispatcher()) {
                abandonAfter(runMs = 150, waitMs = 5_000, workers) {
                    Thread.sleep(300)
                    finished.countDown()
                    "late"
                }
            }
            delay(50)
            caller.execute {
                busy.countDown()
                check(finished.await(5, TimeUnit.SECONDS))
                Thread.sleep(50)
            }

            assertNull(result.await())
        } finally {
            busy.countDown()
            caller.shutdownNow()
        }
    }

    @Test(timeout = 10_000)
    fun `an on-time failure still propagates when the caller resumes past the run limit (ADR 0060)`() = runBlocking {
        val workers = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        val busy = CountDownLatch(1)
        val failed = CountDownLatch(1)
        workers.launch { busy.await() }
        val caller = Executors.newSingleThreadExecutor()
        try {
            val result = async(caller.asCoroutineDispatcher()) {
                runCatching {
                    abandonAfter(runMs = 150, waitMs = 5_000, workers) {
                        try {
                            throw IllegalStateException("boom")
                        } finally {
                            failed.countDown()
                        }
                    }
                }
            }
            delay(50)
            caller.execute {
                busy.countDown()
                check(failed.await(5, TimeUnit.SECONDS))
                Thread.sleep(250)
            }

            assertEquals("boom", result.await().exceptionOrNull()?.message)
        } finally {
            busy.countDown()
            caller.shutdownNow()
        }
    }
}
