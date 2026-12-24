package com.theoriacodex.app.checks

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreatorCheckDueTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 10 * day
    private fun follow(checkedAt: Long?, attemptedAt: Long?) =
        FollowedCreator(CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1"), "m1")
            .copy(marks = NewPostMarks(checkedAtEpochMs = checkedAt), attemptedAtEpochMs = attemptedAt)

    @Test fun `a skipped creator whose last request was a recent failed attempt waits two days like a successful check (ADR 0250)`() {
        assertFalse(creatorCheckDue(follow(checkedAt = 3 * day, attemptedAt = now - day), setOf("m1"), now))
        assertTrue(creatorCheckDue(follow(checkedAt = 3 * day, attemptedAt = now - 3 * day), setOf("m1"), now))
    }

    @Test fun `a creator that is not skipped follows the ordinary interval (ADR 0250)`() {
        assertTrue(creatorCheckDue(follow(checkedAt = now - day, attemptedAt = now - day), emptySet(), now))
    }
}
