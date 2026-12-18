package com.theoriacodex.app.viewer

import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerSharpWindowsTest {
    private class Decoded {
        var released = false
    }

    private val made = mutableListOf<Decoded>()
    private val windows = ViewerSharpWindows<Decoded> {
        assertFalse("released twice", it.released)
        it.released = true
    }

    @Test fun `every decoded window is released once, whatever replaces or cancels it (ADR 0313)`() = runTest {
        val random = Random(366)
        val decoding = StandardTestDispatcher(testScheduler)
        repeat(300) {
            var wanted: ViewerSharpWindow? = null
            val changes = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
            lateinit var follow: Job
            follow = launch {
                windows.follow(changes, { wanted }, decoding) {
                    if (random.nextInt(12) == 0) follow.cancel()
                    if (random.nextInt(20) == 0) null else Decoded().also(made::add)
                }
            }
            repeat(30) {
                wanted = if (random.nextInt(6) == 0) null else window(random.nextInt(4))
                changes.tryEmit(Unit)
                if (random.nextBoolean()) runCurrent()
                assertFalse("a released window is shown", windows.shown?.second?.released == true)
            }
            if (random.nextBoolean()) advanceUntilIdle()
            follow.cancel()
            advanceUntilIdle()
            if (random.nextBoolean()) windows.onForgotten() else windows.clear()
            assertTrue(made.all { it.released })
        }
        assertTrue("only ${made.size} windows were decoded", made.size > 600)
    }

    @Test fun `a window that fails to decode ends the follow and keeps nothing (ADR 0313)`() = runTest {
        var wanted = window(0)
        val changes = MutableSharedFlow<Unit>(replay = 1)
        var fail = false
        val follow = launch {
            windows.follow(changes, { wanted }, StandardTestDispatcher(testScheduler)) {
                if (fail) null else Decoded().also(made::add)
            }
        }
        changes.emit(Unit)
        advanceUntilIdle()
        assertEquals(wanted, windows.window)
        fail = true
        wanted = window(1)
        changes.emit(Unit)
        advanceUntilIdle()
        assertTrue(follow.isCompleted)
        assertNull(windows.shown)
        assertTrue(made.single().released)
    }

    private fun window(at: Int) = ViewerSharpWindow(sample = 1, rows = at * 100..<at * 100 + 100)
}
