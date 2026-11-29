package com.theoriacodex.app.viewer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UgoiraArchiveSlotsTest {
    @Test
    fun `a waiting card is overtaken by at most three newer viewer requests (ADR 0230)`() = runTest {
        val slots = UgoiraArchiveSlots(1)
        val granted = mutableListOf<String>()
        val finish = mutableMapOf<String, CompletableDeferred<Unit>>()
        fun TestScope.request(name: String, priority: UgoiraArchivePriority) = backgroundScope.launch {
            slots.withSlot({ priority }) {
                granted += name
                finish.getOrPut(name) { CompletableDeferred() }.await()
            }
        }
        request("holder", UgoiraArchivePriority.ACTIVE_VIEWER)
        runCurrent()
        request("card", UgoiraArchivePriority.VISIBLE_CARD)
        runCurrent()

        repeat(UGOIRA_SLOT_MAX_BYPASSES + 1) { index ->
            request("viewer-$index", UgoiraArchivePriority.ACTIVE_VIEWER)
            runCurrent()
            finish.getValue(granted.last()).complete(Unit)
            runCurrent()
        }

        assertEquals(listOf("holder", "viewer-0", "viewer-1", "viewer-2", "card"), granted)
    }
}
