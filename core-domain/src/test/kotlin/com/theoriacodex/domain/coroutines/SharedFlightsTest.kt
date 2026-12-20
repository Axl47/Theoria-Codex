package com.theoriacodex.domain.coroutines

import java.util.concurrent.Executors
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedFlightsTest {
    @Test
    fun `the request runs on the first caller's dispatcher under its own job (ADR 0002)`() = runBlocking {
        val flights = SharedFlights<String, Thread>()
        var firstThread: Thread? = null
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        Executors.newSingleThreadExecutor { task -> Thread(task).also { firstThread = it } }.asCoroutineDispatcher().use { firstDispatcher ->
            val firstCaller = launch(firstDispatcher) {
                flights.share(KEY) {
                    started.complete(Unit)
                    release.await()
                    Thread.currentThread()
                }
            }
            started.await()
            val secondCaller = async(start = CoroutineStart.UNDISPATCHED) { flights.share(KEY) { Thread.currentThread() } }

            firstCaller.cancelAndJoin()
            release.complete(Unit)
            secondCaller.join()

            assertFalse("the request was cancelled with its first caller", secondCaller.isCancelled)
            assertSame(firstThread, secondCaller.await())
        }
    }

    @Test
    fun `overlapping callers share one request and a later caller starts a new one (ADR 0002)`() = runTest {
        val flights = SharedFlights<String, Int>()
        var fetches = 0
        val gate = CompletableDeferred<Unit>()
        val first = async { flights.share(KEY) { fetches++; gate.await(); fetches } }
        val second = async { flights.share(KEY) { fetches++; -1 } }
        runCurrent()
        gate.complete(Unit)

        assertEquals(listOf(1, 1), listOf(first.await(), second.await()))
        assertEquals(2, flights.share(KEY) { ++fetches })
    }

    @Test
    fun `a caller after every waiter left starts a new request while the old one winds down (ADR 0002)`() = runTest {
        val flights = SharedFlights<String, String>()
        val windingDown = CompletableDeferred<Unit>()
        val leaving = launch { flights.share(KEY) { withContext(NonCancellable) { windingDown.await() }; "abandoned" } }
        runCurrent()
        leaving.cancel()
        runCurrent()

        val fresh = async { flights.share(KEY) { "fresh" } }
        runCurrent()
        windingDown.complete(Unit)
        fresh.join()

        assertFalse("the new caller joined the abandoned request", fresh.isCancelled)
        assertEquals("fresh", fresh.await())
    }

    @Test
    fun `the request is cancelled only once every waiter has left (ADR 0002)`() = runTest {
        val flights = SharedFlights<String, String>()
        var cancelled = false
        val first = launch { flights.share(KEY) { try { awaitCancellation() } finally { cancelled = true } } }
        val second = launch { flights.share(KEY) { "unused" } }
        runCurrent()

        first.cancel()
        runCurrent()
        assertFalse("one waiter leaving cancelled the request", cancelled)
        second.cancel()
        runCurrent()
        assertTrue("the request outlived its last waiter", cancelled)
    }

    @Test
    fun `a request its owner runs keeps running after every waiter left, and a later caller joins it (ADR 0002)`() = runTest {
        val flights = SharedFlights<String, Int>(backgroundScope)
        var fetches = 0
        val release = CompletableDeferred<Unit>()
        val leaving = launch { flights.share(KEY) { fetches++; release.await(); fetches } }
        runCurrent()
        leaving.cancelAndJoin()

        val later = async { flights.share(KEY) { ++fetches } }
        runCurrent()
        release.complete(Unit)

        assertEquals(listOf(1, 1), listOf(later.await(), fetches))
    }

    @Test
    fun `cancelling orphans stops an owned request no one waits on, and one still waited on once its last waiter leaves (ADR 0135)`() = runTest {
        val flights = SharedFlights<String, Int>(backgroundScope)
        val stopped = mutableListOf<String>()
        fun CoroutineScope.ask(key: String) = async {
            flights.share(key) {
                try {
                    awaitCancellation()
                } finally {
                    stopped += key
                }
            }
        }
        val orphaned = ask("orphan")
        val waiting = ask(KEY)
        val untouched = ask("later")
        runCurrent()
        orphaned.cancelAndJoin()

        flights.cancelOrphans()
        runCurrent()
        assertEquals(listOf("orphan"), stopped.toList())
        waiting.cancelAndJoin()
        runCurrent()
        val fresh = async { flights.share("orphan") { 2 } }

        assertEquals(listOf("orphan", KEY), stopped.toList())
        assertEquals(2, fresh.await())
        assertTrue(untouched.isActive)
        untouched.cancel()
    }

    @Test
    fun `under any order of joins, leaves and orphan cancels, a waiting caller always gets its value and only abandoned requests stop (ADR 0135)`() {
        repeat(RANDOM_RUNS) { seed -> randomRun(Random(seed), seed) }
    }

    private fun randomRun(random: Random, seed: Int) = runTest {
        val flights = SharedFlights<Int, Int>(backgroundScope)
        val gates = mutableMapOf<Int, CompletableDeferred<Int>>()
        val running = mutableMapOf<Int, Int>()
        val marked = mutableSetOf<Int>()
        val mustStop = mutableSetOf<Int>()
        val stopped = mutableSetOf<Int>()
        val callers = mutableListOf<Pair<Int, Deferred<Int>>>()
        val left = mutableSetOf<Deferred<Int>>()
        var fetches = 0
        fun waitingOn(key: Int) = callers.any { (asked, caller) -> asked == key && caller !in left && caller.isActive }
        repeat(RANDOM_STEPS) {
            val key = random.nextInt(RANDOM_KEYS)
            when (random.nextInt(4)) {
                0 -> callers += key to async {
                    flights.share(key) {
                        val fetch = ++fetches
                        running[key] = fetch
                        var finished = false
                        try {
                            gates.getOrPut(key) { CompletableDeferred() }.await().also { finished = true }
                        } finally {
                            if (!finished) stopped += fetch
                            if (running[key] == fetch) running.remove(key)
                        }
                    }
                }
                1 -> callers.filter { it.second !in left && it.second.isActive }.randomOrNull(random)?.let { (asked, caller) ->
                    left += caller
                    caller.cancel()
                    running[asked]?.takeIf { it in marked && !waitingOn(asked) }?.let(mustStop::add)
                }
                2 -> {
                    marked += running.values
                    mustStop += running.filterKeys { !waitingOn(it) }.values
                    flights.cancelOrphans()
                }
                else -> gates.remove(key)?.complete(key)
            }
            runCurrent()
        }
        (0 until RANDOM_KEYS).forEach { gates.getOrPut(it) { CompletableDeferred() }.complete(-1) }
        runCurrent()
        callers.filter { it.second !in left }.forEach { (_, caller) ->
            assertTrue("seed $seed: a waiting caller was cancelled", runCatching { caller.await() }.isSuccess)
        }
        assertEquals("seed $seed: exactly the abandoned requests stopped", mustStop, stopped)
    }

    private companion object {
        const val KEY = "post"
        const val RANDOM_RUNS = 200
        const val RANDOM_STEPS = 40
        const val RANDOM_KEYS = 3
    }
}
