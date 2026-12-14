package com.theoriacodex.domain.coroutines

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapConcurrentTest {
    @Test fun `results keep input order when completions arrive in reverse`() = runTest {
        val replies = List(4) { CompletableDeferred<String>() }
        val finished = mutableListOf<Int>()
        val results = async {
            replies.indices.toList().mapConcurrent(concurrency = 4) { index -> replies[index].await().also { finished += index } }
        }
        runCurrent()

        replies.indices.reversed().forEach { index -> replies[index].complete("r$index"); runCurrent() }

        assertEquals(listOf(3, 2, 1, 0), finished)
        assertEquals(listOf("r0", "r1", "r2", "r3"), results.await())
    }

    @Test fun `no more than the given number of transforms run at once`() = runTest {
        val replies = List(5) { CompletableDeferred<Unit>() }
        val started = mutableListOf<Int>()
        var inFlight = 0
        var peak = 0
        val results = async {
            replies.indices.toList().mapConcurrent(concurrency = 2) { index ->
                started += index
                peak = maxOf(peak, ++inFlight)
                try { replies[index].await() } finally { inFlight-- }
                index
            }
        }
        runCurrent()
        assertEquals(listOf(0, 1), started)

        replies.forEach { it.complete(Unit); runCurrent() }

        assertEquals(2, peak)
        assertEquals(listOf(0, 1, 2, 3, 4), results.await())
    }

    @Test fun `a failing transform cancels the suspended ones and its exception reaches the caller`() = runTest {
        val cancelled = mutableListOf<Int>()

        val error = runCatching {
            listOf(0, 1, 2, 3).mapConcurrent(concurrency = 4) { index ->
                if (index == 2) {
                    yield()
                    throw IOException("item 2")
                }
                try { awaitCancellation() } finally { cancelled += index }
            }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals("item 2", error?.message)
        assertEquals(listOf(0, 1, 3), cancelled.sorted())
    }

    @Test fun `cancelling the caller cancels every running transform and starts no queued one`() = runTest {
        val started = mutableListOf<Int>()
        val cancelled = mutableListOf<Int>()
        val caller = launch {
            listOf(0, 1, 2).mapConcurrent(concurrency = 2) { index ->
                started += index
                try { awaitCancellation() } finally { cancelled += index }
            }
        }
        runCurrent()

        caller.cancel()
        runCurrent()

        assertTrue(caller.isCancelled)
        assertEquals(listOf(0, 1), started)
        assertEquals(listOf(0, 1), cancelled.sorted())
    }

    @Test fun `a concurrency of zero is refused`() = runTest {
        val error = runCatching { listOf(1).mapConcurrent(concurrency = 0) { it } }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }
}
