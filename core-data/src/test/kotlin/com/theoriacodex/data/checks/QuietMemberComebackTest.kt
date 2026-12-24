package com.theoriacodex.data.checks

import com.theoriacodex.data.repository.CheckResult
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.followMembers
import com.theoriacodex.data.repository.linkCreators
import com.theoriacodex.data.repository.unlinkCreator
import com.theoriacodex.data.storage.PostStorageCodec
import com.theoriacodex.data.storage.PostStorageRecord
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietMemberComebackTest {
    private val day = 24 * 60 * 60 * 1000L
    private val loud = CreatorProfile(SourceKey.PIXIV, "Loud", "1", uploadsQuery = "user:1")
    private val quiet = CreatorProfile(SourceKey.IWARA, "Quiet", "2", uploadsQuery = "user:2")

    private fun post(source: SourceKey, id: String): Post = requireNotNull(PostStorageCodec.decode(PostStorageRecord(source = source.id, sourcePostId = id)))

    private class Fixture {
        val settings = InMemorySettingsRepository()
        val follows = CreatorFollowsRepository(settings)
        val alerts = UnitAlerts(InMemoryUiRestoreRepository())

        suspend fun units(): List<CheckedUnit> {
            val current = settings.observeSettings().first()
            return creatorUnits(current.followedCreators, current.creatorAliases)
        }

        suspend fun check(at: Long, posts: Map<CreatorProfile, List<Post>>) {
            val byMembership = settings.observeSettings().first().followedCreators.associate { it.membershipId to it.creator }
            follows.recordChecks(posts.entries.associate { (creator, page) -> byMembership.entries.first { it.value.followKey() == creator.followKey() }.key to CheckResult(page, at) }, at)
        }

        suspend fun announce(at: Long): List<CheckedUnit> {
            val posted = mutableListOf<CheckedUnit>()
            alerts.announce(
                at,
                live = { units() },
                post = { units -> posted += units; units.mapTo(HashSet()) { it.id } },
                consume = { follows.markAnnounced(settings.observeSettings().first().followedCreators.associate { it.membershipId to it.marks.unannouncedPostIds.toSet() }) },
            )
            return posted
        }
    }

    private suspend fun Fixture.skipTheLoudOne() {
        check(0L, mapOf(loud to listOf(post(loud.source, "l0")), quiet to listOf(post(quiet.source, "q0"))))
        alerts.sync(units(), 0L)
        var seen = listOf(post(loud.source, "l0"))
        (1..3).forEach { n ->
            seen = listOf(post(loud.source, "l$n")) + seen
            check(n * day, mapOf(loud to seen))
            assertTrue(announce(n * day).isNotEmpty())
        }
        seen = listOf(post(loud.source, "l4")) + seen
        check(40 * day, mapOf(loud to seen))
        assertTrue(announce(40 * day).isEmpty())
    }

    @Test fun `a quiet linked member's first post after sixty days notifies though the group is Skipped (ADR 0250, 0251)`() = runTest {
        val f = Fixture()
        f.follows.linkCreators(loud, quiet)
        f.follows.followMembers(listOf(loud, quiet))
        f.skipTheLoudOne()

        f.check(70 * day, mapOf(quiet to listOf(post(quiet.source, "q1"), post(quiet.source, "q0"))))

        val posted = f.announce(70 * day)
        assertEquals(1, posted.size)
        assertTrue(posted.single().comeback)
    }

    @Test fun `linking an already Skipped creator with a quiet one still lets the quiet one's first post notify (ADR 0250, 0251)`() = runTest {
        val f = Fixture()
        f.follows.followMembers(listOf(loud, quiet))
        f.skipTheLoudOne()
        f.follows.linkCreators(loud, quiet)
        f.alerts.sync(f.units(), 41 * day)

        f.check(70 * day, mapOf(quiet to listOf(post(quiet.source, "q1"), post(quiet.source, "q0"))))

        assertTrue(f.announce(70 * day).single().comeback)
    }

    @Test fun `a creator quiet since its first check is back on its first post after sixty days, not before (ADR 0250)`() = runTest {
        val f = Fixture()
        f.follows.followMembers(listOf(quiet))
        f.check(0L, mapOf(quiet to listOf(post(quiet.source, "q0"))))
        f.check(30 * day, mapOf(quiet to listOf(post(quiet.source, "q0"))))

        f.check(59 * day, mapOf(quiet to listOf(post(quiet.source, "q1"), post(quiet.source, "q0"))))
        assertFalse(f.units().single().comeback)

        val later = Fixture()
        later.follows.followMembers(listOf(quiet))
        later.check(0L, mapOf(quiet to listOf(post(quiet.source, "q0"))))
        later.check(60 * day, mapOf(quiet to listOf(post(quiet.source, "q1"), post(quiet.source, "q0"))))
        assertTrue(later.units().single().comeback)
    }

    private suspend fun Fixture.baselines() = settings.observeSettings().first().followedCreators.associate { it.membershipId to it.marks.baselineAtEpochMs }

    @Test fun `a linked quiet member from before the update, in a Skipped group, notifies as a comeback on its first post after sixty days of its stored check (ADR 0250, 0251)`() = runTest {
        val f = Fixture()
        f.follows.followMembers(listOf(loud))
        f.settings.updateSettings {
            it.copy(
                followedCreators = it.followedCreators + FollowedCreator(quiet, "m", NewPostMarks(listOf("q0"), listOf("q0"), day)),
                creatorAliases = listOf(listOf(loud, quiet)),
            )
        }
        f.check(0L, mapOf(loud to listOf(post(loud.source, "l0"))))
        f.alerts.sync(f.units(), 0L)
        var seen = listOf(post(loud.source, "l0"))
        (1..3).forEach { n ->
            seen = listOf(post(loud.source, "l$n")) + seen
            f.check(n * day, mapOf(loud to seen))
            assertTrue(f.announce(n * day).isNotEmpty())
        }
        f.check(40 * day, mapOf(loud to listOf(post(loud.source, "l4")) + seen))
        assertTrue(f.announce(40 * day).isEmpty())

        f.check(71 * day, mapOf(quiet to listOf(post(quiet.source, "q1"), post(quiet.source, "q0"))))

        assertEquals(day, f.baselines().getValue("m"))
        assertTrue(f.announce(71 * day).single().comeback)
    }

    @Test fun `the first check of an ordinary follow from before the update notifies nothing falsely and later additions count from it (ADR 0250)`() = runTest {
        val f = Fixture()
        f.settings.updateSettings { it.copy(followedCreators = listOf(FollowedCreator(quiet, "m", NewPostMarks(listOf("q0"), listOf("q0"), 99 * day)))) }
        f.alerts.sync(f.units(), 0L)

        f.check(100 * day, mapOf(quiet to listOf(post(quiet.source, "q0"))))
        assertEquals(mapOf("m" to 99 * day), f.baselines())
        assertTrue(f.announce(100 * day).isEmpty())

        f.check(101 * day, mapOf(quiet to listOf(post(quiet.source, "q1"), post(quiet.source, "q0"))))
        assertFalse(f.units().single().comeback)
    }

    @Test fun `unfollow with Undo, unlink and relink keep a baseline, and following again after a real unfollow starts fresh (ADR 0250)`() = runTest {
        val f = Fixture()
        f.follows.followMembers(listOf(loud, quiet))
        f.check(5 * day, mapOf(loud to listOf(post(loud.source, "l0")), quiet to listOf(post(quiet.source, "q0"))))
        val stamped = f.baselines()
        assertEquals(setOf(5 * day), stamped.values.toSet())

        f.follows.linkCreators(loud, quiet)
        f.follows.unlinkCreator(quiet)
        f.follows.linkCreators(loud, quiet)
        assertEquals(stamped, f.baselines())

        f.follows.restore(requireNotNull(f.follows.unfollow(listOf(quiet))))
        assertEquals(stamped, f.baselines())

        f.follows.unfollow(listOf(quiet))
        f.follows.followMembers(listOf(quiet))
        f.check(9 * day, mapOf(quiet to listOf(post(quiet.source, "q0"))))
        assertEquals(9 * day, f.baselines().getValue(f.settings.observeSettings().first().followedCreators.last().membershipId))
    }
}
