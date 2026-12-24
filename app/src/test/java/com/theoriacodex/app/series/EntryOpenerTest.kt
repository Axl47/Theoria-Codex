package com.theoriacodex.app.series

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EntryOpenerTest {
    private val failures = mutableListOf<String?>()

    @Test
    fun `an entry that fails to open is reported and leaves the page's scope running (ADR 0192)`() = runTest {
        val page = page()
        val opener = opener(page)

        opener.open { error("open") }
        assertNull(opener.openShared<String> { error("shared") })

        assertEquals(listOf("open", "shared"), failures)
        assertTrue(page.isActive)
        assertEquals("opened", opener.openShared { "opened" })
    }

    @Test
    fun `an open that is replaced or dismissed is cancelled, not reported (ADR 0192)`() = runTest {
        val page = page()
        val opener = opener(page)
        val replaced = CompletableDeferred<Unit>()

        opener.open { try { awaitCancellation() } finally { replaced.complete(Unit) } }
        val shared = page.async { opener.openShared<String> { awaitCancellation() } }
        opener.dismissShared()

        assertTrue(replaced.isCompleted)
        assertTrue(shared.isCancelled)
        assertEquals(emptyList<String?>(), failures)
        assertTrue(page.isActive)
    }

    private fun TestScope.page() = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + Job())

    private fun opener(page: CoroutineScope) = EntryOpener(page) { failures += it.message }
}
