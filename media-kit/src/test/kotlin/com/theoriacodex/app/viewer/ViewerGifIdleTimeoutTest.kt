package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.spool.SpoolView
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerGifIdleTimeoutTest {
    @Test
    fun `an idle timeout armed under one transfer does not fail the download once the spool has moved on, and the next transfer still times out on its own window (ADR 0238)`() = runTest {
        val first = SpoolView(transferId = 1, contiguousPrefix = 100, totalLength = 1_000, outcome = null)
        val next = SpoolView(transferId = 2, contiguousPrefix = 0, totalLength = null, outcome = null)
        var current = first
        val views = MutableSharedFlow<SpoolView>(replay = 1)
        views.emit(first)
        val watcher = async { runCatching { failWhenIdle(views, { current }, IDLE_MS) } }
        runCurrent()

        advanceTimeBy(IDLE_MS / 2)
        current = next
        advanceTimeBy(IDLE_MS / 2)
        runCurrent()
        assertTrue("the first transfer's timer failed the download after the spool moved on", watcher.isActive)

        views.emit(next)
        advanceTimeBy(IDLE_MS - 1)
        runCurrent()
        assertTrue(watcher.isActive)

        advanceTimeBy(1)
        runCurrent()
        assertTrue(watcher.isCompleted)
        assertTrue(watcher.await().exceptionOrNull() is IOException)
    }

    private companion object {
        const val IDLE_MS = 120_000L
    }
}
