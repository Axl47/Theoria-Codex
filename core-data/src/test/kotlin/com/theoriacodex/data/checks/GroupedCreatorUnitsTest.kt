package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.CheckResult
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.followMembers
import com.theoriacodex.data.repository.linkCreators
import com.theoriacodex.data.repository.unlinkCreator
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupedCreatorUnitsTest {
    private val a = CreatorProfile(SourceKey.PIXIV, "A", "1", uploadsQuery = "user:1")
    private val b = CreatorProfile(SourceKey.IWARA, "B", "2", uploadsQuery = "user:2")

    private fun post(source: SourceKey, id: String): Post = requireNotNull(
        com.theoriacodex.data.storage.PostStorageCodec.decode(
            com.theoriacodex.data.storage.PostStorageRecord(source = source.id, sourcePostId = id),
        ),
    )

    private class Fixture {
        val settings = InMemorySettingsRepository()
        val follows = CreatorFollowsRepository(settings)
        val store = InMemoryUiRestoreRepository()
        val alerts = UnitAlerts(store)
        suspend fun units(): List<CheckedUnit> {
            val current = settings.observeSettings().first()
            return creatorUnits(current.followedCreators, current.creatorAliases)
        }
    }

    @Test fun `a group followed together baselines on its first check, so nothing is unread or announced`() = runTest {
        val f = Fixture()
        f.follows.linkCreators(a, b)
        f.follows.followMembers(listOf(a, b))
        f.follows.recordChecks(
            f.settings.observeSettings().first().followedCreators.associate {
                it.membershipId to CheckResult(listOf(post(it.creator.source, "x1"), post(it.creator.source, "x2")), 10L)
            },
            10L,
        )
        val unit = f.units().single()
        assertEquals(0, unit.unread)
        assertFalse(unit.unannounced)
    }

    @Test fun `link and unlink change the unit set and the alert store follows it`() = runTest {
        val f = Fixture()
        f.follows.followMembers(listOf(a, b))
        val head = f.settings.observeSettings().first().followedCreators.map { it.membershipId }
        assertEquals(head.map { "creator:$it" }, f.units().map { it.id.value })
        f.alerts.sync(f.units(), 1L)
        f.follows.linkCreators(a, b)
        assertEquals(listOf("creator:${head[0]}"), f.units().map { it.id.value })
        f.alerts.sync(f.units(), 2L)
        assertEquals(setOf("creator:${head[0]}"), f.store.observeUnitAlerts().first().keys)
        f.follows.unlinkCreator(b)
        f.alerts.sync(f.units(), 3L)
        val alerts = f.store.observeUnitAlerts().first()
        assertEquals(head.map { "creator:$it" }.toSet(), alerts.keys)
        assertEquals(3L, alerts.getValue("creator:${head[1]}").baselineAt)
    }

    @Test fun `unfollowing the head hands the unit to the next followed member`() = runTest {
        val f = Fixture()
        f.follows.linkCreators(a, b)
        f.follows.followMembers(listOf(a, b))
        val memberships = f.settings.observeSettings().first().followedCreators.map { it.membershipId }
        f.follows.unfollow(listOf(a))
        assertEquals(listOf("creator:${memberships[1]}"), f.units().map { it.id.value })
    }

    @Test fun `opening a linked creator engages its one unit`() = runTest {
        val f = Fixture()
        f.follows.linkCreators(a, b)
        f.follows.followMembers(listOf(a, b))
        val unit = f.units().single()
        f.store.updateUnitAlerts { mapOf(unit.id.value to UnitAlert(pending = 2, since = 5L, listed = true)) }
        val settings = f.settings.observeSettings().first()
        f.alerts.engage(requireNotNull(creatorUnitId(settings.followedCreators, settings.creatorAliases, listOf(b))))
        val alert = f.store.observeUnitAlerts().first().getValue(unit.id.value)
        assertEquals(0, alert.pending)
        assertTrue(!alert.listed)
    }
}
