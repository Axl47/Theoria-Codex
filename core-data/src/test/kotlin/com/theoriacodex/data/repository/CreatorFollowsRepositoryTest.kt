package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.PostStorageCodec
import com.theoriacodex.data.storage.PostStorageRecord
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.domain.testing.FakeSourceAdapter

class CreatorFollowsRepositoryTest {
    private val creator = CreatorProfile(SourceKey.PIXIV, "Artist", "42", uploadsQuery = "user:42")

    private fun post(id: String, source: String = "PIXIV", at: Long? = null) =
        requireNotNull(PostStorageCodec.decode(PostStorageRecord(source = source, sourcePostId = id, createdAtEpochMs = at)))

    @Test fun `identity ignores display changes and remains source scoped (ADR 0019)`() = runTest {
        val settings = InMemorySettingsRepository()
        val repository = CreatorFollowsRepository(settings)
        repository.follow(creator, emptyList())
        repository.follow(creator.copy(displayName = "Renamed"), emptyList())
        assertEquals(1, repository.observe().first().size)
        assertNotEquals(creator.followKey(), creator.copy(source = SourceKey.IWARA).followKey())
        val oldMembership = repository.observe().first().single()
        repository.unfollow(listOf(creator))
        repository.follow(creator, emptyList())
        repository.recordChecks(mapOf(oldMembership.membershipId to CheckResult(emptyList(), 123L)), 123L)
        assertEquals(null, repository.observe().first().single().marks.checkedAtEpochMs)
    }

    @Test fun `a first check leaves posts dated after the follow new, and seeds older and undated ones (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository()) { 1_000L }
        repository.follow(creator, emptyList())
        val id = repository.observe().first().single().membershipId
        repository.markSeen(listOf(PostId(creator.source, "shown")), listOf(creator))
        val page = listOf(post("new", at = 1_500L), post("shown", at = 1_400L), post("old", at = 500L), post("undated"))

        repository.recordChecks(mapOf(id to CheckResult(page, 2_000L)), 2_000L)

        val follow = repository.observe().first().single()
        assertEquals(listOf("new"), follow.marks.newPostIds)
        assertEquals(listOf("new"), follow.marks.unannouncedPostIds)
        assertEquals(2_000L, follow.marks.addedAtEpochMs)
        assertEquals(false, follow.marks.comeback)
    }

    @Test fun `a date far past the check counts as no date (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository()) { 1_000L }
        repository.follow(creator, emptyList())
        val id = repository.observe().first().single().membershipId

        repository.recordChecks(mapOf(id to CheckResult(listOf(post("future", at = 900_000_000L)), 2_000L)), 2_000L)

        assertEquals(0, repository.observe().first().single().marks.newPostCount)
    }

    @Test fun `a follow from before follow times were stored seeds its first page (ADR 0019)`() = runTest {
        val settings = InMemorySettingsRepository()
        settings.updateSettings { it.copy(followedCreators = listOf(FollowedCreator(creator, "m"))) }
        val repository = CreatorFollowsRepository(settings)

        repository.recordChecks(mapOf("m" to CheckResult(listOf(post("new", at = 1_500L)), 2_000L)), 2_000L)

        assertEquals(0, repository.observe().first().single().marks.newPostCount)
    }

    @Test fun `check reports new ids and seeing them clears them`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        repository.follow(creator, listOf(post("old")))
        val follow = repository.observe().first().single()
        repository.recordChecks(mapOf(follow.membershipId to CheckResult(listOf(post("new"), post("old"), post("new")), 42L)), 42L)
        assertEquals(1, repository.observe().first().single().marks.newPostCount)
        repository.markSeen(setOf(PostId(SourceKey.PIXIV, "new")))
        assertEquals(0, repository.observe().first().single().marks.newPostCount)
        repository.unfollow(listOf(creator))
        repository.recordChecks(mapOf(follow.membershipId to CheckResult(listOf(post("later")), 43L)), 43L)
        assertTrue(repository.observe().first().isEmpty())
    }

    @Test fun `a post seen on the profile before a check lists it never counts as new (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        repository.follow(creator, listOf(post("old")))
        val follow = repository.observe().first().single()
        repository.markSeen(listOf(PostId(creator.source, "posted after the check")), listOf(creator))
        repository.recordChecks(mapOf(follow.membershipId to CheckResult(listOf(post("posted after the check"), post("unseen"), post("old")), 42L)), 42L)
        assertEquals(listOf("unseen"), repository.observe().first().single().newPostIds.map { it.sourcePostId })
    }

    @Test fun `a linked group's page records a shown post only for the members that supplied it (ADR 0251)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        val partner = CreatorProfile(SourceKey.PIXIV, "Artist", "43", uploadsQuery = "user:43")
        repository.follow(creator, emptyList())
        repository.follow(partner, emptyList())
        val ids = listOf("mine", "theirs", "shared").associateWith { PostId(SourceKey.PIXIV, it) }
        val suppliers = mapOf(
            ids.getValue("mine") to setOf(creator.followKey()),
            ids.getValue("theirs") to setOf(partner.followKey()),
            ids.getValue("shared") to setOf(creator.followKey(), partner.followKey()),
        )
        repository.markSeen(ids.values, listOf(creator, partner), suppliers)
        val seen = repository.observe().first().associate { it.creator to it.marks.userSeenPostIds.toSet() }
        assertEquals(setOf("mine", "shared"), seen.getValue(creator))
        assertEquals(setOf("theirs", "shared"), seen.getValue(partner))
    }

    @Test fun `following marks the posts it was shown as seen, so only later posts count as new (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())

        repository.follow(creator, listOf(post("shown"), post("elsewhere", source = "GELBOORU"), post("also shown")))
        val follow = repository.observe().first().single()
        repository.recordChecks(mapOf(follow.membershipId to CheckResult(listOf(post("later"), post("shown"), post("also shown")), 42L)), 42L)

        assertEquals(listOf("shown", "also shown"), follow.marks.latestPostIds)
        assertEquals(1, repository.observe().first().single().marks.newPostCount)
    }

    @Test fun `a follow check stamps its result when it arrived and keeps its start time as the claim (ADR 0152)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        repository.follow(creator, listOf(post("old")))

        CreatorChecks(repository, FakeRegistry(CreatorPages(listOf(post("new"), post("old")))), clock = { 120L }).run(100L, { true }, CheckLanes(perSource = 1))

        val follow = repository.observe().first().single()
        assertEquals(120L, follow.marks.checkedAtEpochMs)
        assertEquals(100L, follow.attemptedAtEpochMs)
        assertEquals(1, follow.marks.newPostCount)
    }

    @Test fun `cards the profile shows after a follow leave its baseline, and undo restores the follow as it was then (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        repository.follow(creator, listOf(post("on screen"), post("below")))

        repository.markSeen(listOf(PostId(creator.source, "on screen")), listOf(creator))
        val follow = repository.observe().first().single()
        repository.restore(requireNotNull(repository.unfollow(listOf(creator))))

        assertEquals(listOf("below"), follow.marks.baselinePostIds)
        assertEquals(listOf("on screen"), follow.marks.userSeenPostIds)
        assertEquals(listOf(follow), repository.observe().first())
    }

    @Test fun `restore puts the removed record back in place unless the creator was followed again (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        val other = creator.copy(profileId = "7", uploadsQuery = "user:7")
        repository.follow(creator, emptyList())
        repository.follow(other, emptyList())
        val before = repository.observe().first()
        val removed = requireNotNull(repository.unfollow(listOf(creator)))
        assertEquals(0, removed.items.single().index)
        assertEquals(null, repository.unfollow(listOf(creator)))
        assertEquals(null, repository.seenMarkKeys(listOf(creator)))
        repository.restore(removed)
        assertEquals(before, repository.observe().first())
        assertEquals(emptySet<String>(), repository.seenMarkKeys(listOf(creator)))

        repository.unfollow(listOf(creator))
        repository.follow(creator, emptyList())
        val refollowed = repository.observe().first().last()
        repository.restore(removed)
        assertEquals(listOf(before[1], refollowed), repository.observe().first())
    }

    @Test fun `the follow list stops at 200 and an undo into a full list is refused whole (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        fun numbered(i: Int) = creator.copy(profileId = "$i", uploadsQuery = "user:$i")
        repeat(200) { repository.follow(numbered(it), emptyList()) }
        assertTrue(runCatching { repository.follow(numbered(200), emptyList()) }.isFailure)
        assertEquals(200, repository.observe().first().size)
        val removed = requireNotNull(repository.unfollow(listOf(numbered(0))))
        repository.follow(numbered(200), emptyList())
        val refilled = repository.observe().first()
        assertTrue(runCatching { repository.restore(removed) }.isFailure)
        assertEquals(refilled, repository.observe().first())
    }

    @Test fun `follow records round trip and old settings decode empty`() {
        val follow = FollowedCreator(creator, "membership", NewPostMarks(listOf("seen"), listOf("seen", "new"), 42L))
        val record = SettingsStoreRecord.fromDomain(AppSettings(followedCreators = listOf(follow)))
        val decoded = DurableJson.decodeFromString<SettingsStoreRecord>(DurableJson.encodeToString(record)).toDomain()
        assertEquals(follow, decoded.followedCreators.single())
        assertEquals(1, decoded.followedCreators.single().marks.newPostCount)
        assertTrue(DurableJson.decodeFromString<SettingsStoreRecord>("{}").toDomain().followedCreators.isEmpty())
    }

    @Test fun `a follow stored by v2_4_0 loads every mark and is written back unchanged (ADR 0019)`() {
        val stored = """{"source":"PIXIV","name":"Artist","profileId":"42","uploadsQuery":"user:42","membershipId":"m",""" +
            """"seenPostIds":["2","1"],"latestPostIds":["3","2","1"],"checkedAtEpochMs":5,"attemptedAtEpochMs":6,"addedAtEpochMs":4,""" +
            """"unannounced":["3"],"comeback":true,"baselineAtEpochMs":2,"followedAtEpochMs":1,"baselinePostIds":["1"]}"""

        val follow = requireNotNull(DurableJson.decodeFromString(FollowedCreatorRecord.serializer(), stored).toDomain())

        assertEquals(NewPostMarks(listOf("2", "1"), listOf("3", "2", "1"), 5, 4, listOf("3"), true, 2, listOf("1")), follow.marks)
        assertEquals(listOf(6L, 1L), listOf(follow.attemptedAtEpochMs, follow.followedAtEpochMs))
        assertEquals(stored, DurableJson.encodeToString(FollowedCreatorRecord.serializer(), FollowedCreatorRecord.fromDomain(follow)))
    }

    private class CreatorPages(private val posts: List<Post>) :
        SourceAdapter by FakeSourceAdapter(SourceKey.PIXIV),
        CreatorPostsSourceAdapter {
        override suspend fun searchCreatorPosts(creator: CreatorProfile, pageToken: String?) = Page(posts, null)
    }
}
