package com.theoriacodex.app.vision

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignatureRevisionTest {
    @Test
    fun `the revision rises once per settled burst of writes and not for the first emission (ADR 0278)`() = runTest {
        val writes = MutableStateFlow(0)
        val revision = signatureRevision(writes.map { }, backgroundScope)
        advanceTimeBy(LIBRARY_SETTLE_MS * 2)
        runCurrent()
        assertEquals(0L, revision.value)

        repeat(5) {
            writes.value++
            advanceTimeBy(LIBRARY_SETTLE_MS / 4)
        }
        assertEquals(0L, revision.value)
        advanceTimeBy(LIBRARY_SETTLE_MS)
        runCurrent()
        assertEquals(1L, revision.value)

        writes.value++
        advanceTimeBy(LIBRARY_SETTLE_MS + 1)
        runCurrent()
        assertEquals(2L, revision.value)
    }
}
