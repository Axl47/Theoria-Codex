package com.theoriacodex.app.media.spool

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoolKeyLocksTest {
    @Test
    fun `a cancelled waiter that has not left its slot yet does not count as holding the key (ADR 0236)`() = runBlocking {
        val locks = SpoolKeyLocks()
        val executor = Executors.newSingleThreadExecutor()
        val stalled = CountDownLatch(1)
        try {
            val hold = checkNotNull(locks.tryLock(KEY))
            val waiter = launch(executor.asCoroutineDispatcher(), CoroutineStart.UNDISPATCHED) { locks.withLock(KEY) { } }
            executor.execute { stalled.await() }
            waiter.cancel()
            hold.release()
            assertTrue("the cancelled waiter has not left its slot", KEY in locks.busy())
            assertEquals("nobody holds the key, so retention may decide its entry", emptySet<String>(), locks.held())
            stalled.countDown()
            waiter.join()
            assertEquals(emptySet<String>(), locks.busy())
        } finally {
            stalled.countDown()
            executor.shutdown()
        }
    }

    private companion object {
        const val KEY = "key"
    }
}
