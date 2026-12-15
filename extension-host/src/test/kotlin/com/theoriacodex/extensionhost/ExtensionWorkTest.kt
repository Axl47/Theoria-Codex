package com.theoriacodex.extensionhost

import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionWorkTest {
    private val handed = LinkedBlockingQueue<Throwable>()
    private val work = ExtensionWork({ handed += it }, System::nanoTime)

    @Test(timeout = 10_000)
    fun `a fatal error raised after its caller stopped waiting still reaches the crash handler (ADR 0280)`() = runBlocking {
        val lane = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
        val release = CountDownLatch(1)
        val exhausted = OutOfMemoryError("late")

        assertNull(work.limited<Unit>(lane, runMs = 100) { awaitIgnoringInterrupts(release); throw exhausted })
        assertTrue(handed.isEmpty())
        release.countDown()

        assertSame(exhausted, handed.poll(5, TimeUnit.SECONDS))
    }

    @Test
    fun `a fatal error wrapped by reflection, a future or the loader is handed over, and the caller still sees the wrapper (ADR 0280)`() {
        val exhausted = OutOfMemoryError("wrapped")
        val wrappers = listOf(InvocationTargetException(exhausted), ExecutionException(exhausted), ExtensionRejectedException("rejected", exhausted))

        wrappers.forEach { wrapper -> assertSame(wrapper, assertFailsWith<Throwable> { work.guarded { throw wrapper } }) }

        assertEquals(wrappers.map { exhausted }, handed.toList())
    }

    @Test
    fun `an ordinary failure, or a cancellation caused by a fatal error elsewhere, is not handed over (ADR 0280)`() {
        val elsewhere = CancellationException("stopped").apply { initCause(OutOfMemoryError("elsewhere")) }
        val thrown = listOf(IllegalStateException("bad html"), NoClassDefFoundError("missing"), IllegalStateException("wrapped", AssertionError()), elsewhere)

        thrown.forEach { failure -> assertSame(failure, assertFailsWith<Throwable> { work.guarded { throw failure } }) }

        assertTrue(handed.isEmpty())
    }

    @Test(timeout = 5_000)
    fun `a failure whose causes loop is still answered (ADR 0280)`() {
        val first = IllegalStateException("first")
        first.initCause(IllegalStateException("second", first))

        assertNull(first.fatalCause())
    }

}

internal tailrec fun awaitIgnoringInterrupts(latch: CountDownLatch) {
    if (runCatching { latch.await() }.isFailure) awaitIgnoringInterrupts(latch)
}
