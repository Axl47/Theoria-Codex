package com.theoriacodex.app.codex

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryReadsTest {
    @Test fun `a failed Library read says so once, and a retry shows the Library when it can be read (ADR 0296)`() = runTest {
        val disk = MutableStateFlow(listOf("a"))
        var failing = true
        val reads = flow {
            check(!failing) { "disk" }
            emitAll(disk)
        }
        val seen = mutableListOf<LibraryRead<List<String>>>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { reads.libraryReads().collect { seen += it } }

        assertEquals(listOf(LibraryRead.Failed), seen)
        advanceTimeBy(1_001)
        assertEquals(listOf(LibraryRead.Failed), seen)
        failing = false
        advanceTimeBy(2_001)
        disk.value = listOf("b")
        assertEquals(listOf(LibraryRead.Failed, LibraryRead.Ready(listOf("a")), LibraryRead.Ready(listOf("b"))), seen)
        collecting.cancel()
    }

    @Test fun `a failure after the Library was read keeps it shown while it is read again (ADR 0296)`() = runTest {
        var broken = true
        val reads = flow {
            emit(if (broken) "a" else "b")
            if (broken) {
                broken = false
                error("disk")
            }
        }
        val shown = mutableListOf<LibraryRead<String>>()
        launch(UnconfinedTestDispatcher(testScheduler)) { reads.libraryReads().collect { shown += it } }

        assertEquals(listOf(LibraryRead.Ready("a")), shown)
        advanceTimeBy(1_001)
        assertEquals(listOf(LibraryRead.Ready("a"), LibraryRead.Ready("b")), shown)
    }

    @Test fun `retries back off from one second to thirty`() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (0..6).map(::libraryRetryDelayMs))
        assertEquals(30_000L, libraryRetryDelayMs(Int.MAX_VALUE))
    }
}
