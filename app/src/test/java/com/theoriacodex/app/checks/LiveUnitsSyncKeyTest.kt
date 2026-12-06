package com.theoriacodex.app.checks

import com.theoriacodex.data.checks.creatorUnits
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LiveUnitsSyncKeyTest {
    private val first = CreatorProfile(SourceKey.PIXIV, "One", "1", uploadsQuery = "user:1")
    private val second = CreatorProfile(SourceKey.IWARA, "Two", "2", uploadsQuery = "user:2")

    @Test
    fun `following a non-head member of a linked creator changes the sync key though the unit id stays (ADR 0249)`() {
        val groups = listOf(listOf(first, second))
        val head = FollowedCreator(first, "m1")
        val alone = creatorUnits(listOf(head), groups)
        val both = creatorUnits(listOf(head, FollowedCreator(second, "m2")), groups)
        assertEquals(alone.single().id, both.single().id)
        assertNotEquals(alone.syncKey(), both.syncKey())
        assertEquals(both.syncKey(), creatorUnits(listOf(head, FollowedCreator(second, "m2")), groups).syncKey())
    }
}
