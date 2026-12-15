package com.theoriacodex.app.checks

import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.SavedSearchNewPosts
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchCheckDueTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 10 * day
    private fun state(checkedAt: Long, attemptedAt: Long) =
        SavedSearchNewPosts(attempts = mapOf("s1" to attemptedAt), marks = mapOf("s1" to NewPostMarks(checkedAtEpochMs = checkedAt)))

    @Test fun `a skipped saved search whose last request failed waits two days from that attempt (ADR 0250)`() {
        assertFalse(searchCheckDue("s1", setOf("s1"), state(checkedAt = 3 * day, attemptedAt = now - day), now))
        assertTrue(searchCheckDue("s1", setOf("s1"), state(checkedAt = 3 * day, attemptedAt = now - 3 * day), now))
    }

    @Test fun `a saved search that is not skipped is left to the ordinary interval (ADR 0250)`() {
        assertTrue(searchCheckDue("s1", emptySet(), state(checkedAt = now - day, attemptedAt = now - day), now))
    }
}
