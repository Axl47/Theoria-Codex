package com.theoriacodex.sources.http

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestPacerTest {
    @Test
    fun `turns are spaced by the minimum interval and the first turn never waits`() = runTest {
        val pacer = RequestPacer(minIntervalMs = 1_000L) { testScheduler.currentTime }

        pacer.awaitTurn()
        val first = testScheduler.currentTime
        advanceTimeBy(300L)
        pacer.awaitTurn()
        val second = testScheduler.currentTime
        advanceTimeBy(5_000L)
        pacer.awaitTurn()

        assertEquals(0L, first)
        assertEquals(1_000L, second)
        assertEquals(6_000L, testScheduler.currentTime)
    }

    @Test
    fun `a clock that jumps backwards waits at most one interval`() = runTest {
        var offsetMs = 0L
        val pacer = RequestPacer(minIntervalMs = 1_000L) { testScheduler.currentTime + offsetMs }

        pacer.awaitTurn()
        offsetMs = -3_600_000L
        pacer.awaitTurn()

        assertEquals(1_000L, testScheduler.currentTime)
    }

    @Test
    fun `concurrent callers take turns one interval apart`() = runTest {
        val pacer = RequestPacer(minIntervalMs = 500L) { testScheduler.currentTime }

        val turns = List(3) { async { pacer.awaitTurn().let { testScheduler.currentTime } } }.awaitAll()

        assertEquals(listOf(0L, 500L, 1_000L), turns.sorted())
    }

    @Test
    fun `a cancelled wait releases the turn without counting as one`() = runTest {
        val pacer = RequestPacer(minIntervalMs = 1_000L) { testScheduler.currentTime }
        pacer.awaitTurn()

        val waiting = launch { pacer.awaitTurn() }
        runCurrent()
        advanceTimeBy(400L)
        waiting.cancel(CancellationException("query replaced"))
        runCurrent()
        pacer.awaitTurn()

        assertTrue(waiting.isCancelled)
        assertEquals(1_000L, testScheduler.currentTime)
    }
}
