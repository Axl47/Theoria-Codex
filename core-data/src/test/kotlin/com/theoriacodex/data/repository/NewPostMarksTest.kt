package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.PostStorageCodec
import com.theoriacodex.data.storage.PostStorageRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewPostMarksTest {
    @Test fun `first check with nothing seen sets the baseline without counting`() {
        val marks = NewPostMarks().checked(listOf("a", "b"), 10L)
        assertEquals(0, marks.newPostCount)
        assertEquals(10L, marks.checkedAtEpochMs)
    }

    @Test fun `later checks count unseen ids until they are seen`() {
        val marks = NewPostMarks().checked(listOf("a"), 10L).checked(listOf("c", "b", "a", "c"), 20L)
        assertEquals(listOf("c", "b"), marks.newPostIds)
        assertEquals(listOf("b"), marks.seen { it == "c" }.newPostIds)
        val seen = marks.seen()
        assertEquals(0, seen.newPostCount)
        assertEquals(0, seen.checked(listOf("b", "a"), 30L).newPostCount)
        assertEquals(1, seen.checked(listOf("d", "a"), 30L).newPostCount)
    }

    @Test fun `a translation a fold used to hide counts as new only when newer than the newest post its site already listed (ADR 0006)`() {
        val site: (String) -> String = { it.substringBefore(':') }
        val page = listOf("nhentai:4", "nhentai:2", "nhentai:3", "nhentai:1")
        val folded = NewPostMarks().checked(listOf("nhentai:2", "nhentai:1"), 10L, sourceOf = site).seen()
        val unfolded = folded.checked(page, 20L, sourceOf = site)
        assertEquals(listOf("nhentai:4"), unfolded.newPostIds)
        assertEquals(folded.knownPostIds, unfolded.knownPostIds)
        assertEquals(0, unfolded.seen().checked(page, 30L, sourceOf = site).newPostCount)
    }

    @Test fun `seen posts still in the latest check stay seen however far back they were seen (ADR 0019)`() {
        val first = (0 until 200).map { "old$it" }
        val reshown = NewPostMarks().checked(first, 10L).seen { it in first.takeLast(50).toSet() }
        val fresh = (0 until 50).map { "new$it" }
        val marks = reshown.checked(fresh + first.take(150), 20L)
        assertEquals(fresh, marks.newPostIds)
        val after = marks.seen { it in fresh.toSet() }
        assertEquals(emptyList<String>(), after.newPostIds)
        assertEquals(0, after.checked(fresh + first.take(150), 30L).newPostCount)
    }

    @Test fun `a post seen again after a check left it out is not evicted ahead of older ones (ADR 0019)`() {
        val stable = (0 until 197).map { "s$it" }
        val history = NewPostMarks(listOf("a") + stable + listOf("c", "old"), listOf("a") + stable + listOf("c", "old"), 1L)
        val first = history.checked(listOf("c", "x", "a") + stable, 2L).seen { it == "x" }
        val second = first.checked(listOf("y", "x") + stable, 3L).seen { it == "y" }
        assertEquals(0, second.checked(listOf("a") + stable, 4L).newPostCount)
    }

    @Test fun `the first check keeps the posts it listed apart from posts the user saw, until the user sees them (ADR 0019)`() {
        val marks = NewPostMarks(knownPostIds = listOf("s")).checked(listOf("a", "s", "b"), 10L)
        assertEquals(0, marks.newPostCount)
        assertEquals(listOf("a", "b"), marks.baselinePostIds)
        assertEquals(listOf("s"), marks.userSeenPostIds)

        val later = marks.checked(listOf("c", "a", "s", "b"), 20L)
        assertEquals(listOf("c"), later.newPostIds)
        assertEquals(listOf("a", "b"), later.baselinePostIds)
        val shown = later.seen { it == "c" || it == "a" }
        assertEquals(listOf("b"), shown.baselinePostIds)
        assertEquals(setOf("s", "c", "a"), shown.userSeenPostIds.toSet())
    }

    @Test fun `a follow's loaded posts are its baseline until its page shows them (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        val creator = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
        repository.follow(creator, listOf(post("a"), post("b")))
        val follow = repository.observe().first().single()
        assertEquals(listOf("a", "b"), follow.marks.baselinePostIds)
        assertEquals(emptyList<String>(), follow.userSeenMarkKeys)
        assertEquals(listOf("b"), follow.marks.including(listOf("a")).baselinePostIds)
    }

    @Test fun `a follow's baseline post the user is shown while nothing is new becomes seen (ADR 0019)`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        val creator = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
        repository.follow(creator, listOf(post("a"), post("b")))

        repository.markSeen(listOf(PostId(SourceKey.PIXIV, "a")))

        val marks = repository.observe().first().single().marks
        assertEquals(listOf("a"), marks.userSeenPostIds)
        assertEquals(listOf("b"), marks.unseenPostIds)
    }

    @Test fun `baseline posts evicted from the seen list leave the baseline too (ADR 0019)`() {
        val first = (0 until 200).map { "old$it" }
        val marks = NewPostMarks().checked(first, 10L).checked((0 until 200).map { "new$it" }, 20L).seen()
        assertTrue(marks.baselinePostIds.all { it in marks.knownPostIds })
        assertTrue(marks.knownPostIds.size <= MAX_NEW_POST_MARK_IDS)
    }

    @Test fun `marks stored before baselines were kept apart read exactly as before (ADR 0019)`() {
        val stored = """{"seen":["PIXIV:1","PIXIV:2"],"latest":["PIXIV:3","PIXIV:2","PIXIV:1"],"checkedAt":5,"baselineAt":1}"""
        val marks = DurableJson.decodeFromString(NewPostMarks.serializer(), stored)
        assertEquals(listOf("PIXIV:3"), marks.newPostIds)
        assertEquals(marks.knownPostIds, marks.userSeenPostIds)
        val follow = requireNotNull(
            DurableJson.decodeFromString(
                FollowedCreatorRecord.serializer(),
                """{"source":"PIXIV","uploadsQuery":"user:1","membershipId":"m","seenPostIds":["1","2"],"latestPostIds":["3","2","1"],"checkedAtEpochMs":5}""",
            ).toDomain(),
        )
        assertEquals(listOf(PostId(SourceKey.PIXIV, "3")), follow.newPostIds)
        assertEquals(follow.seenMarkKeys, follow.userSeenMarkKeys)
    }

    @Test fun `checks are due when the newest attempt is three hours old`() {
        val hours = 60 * 60 * 1000L
        assertTrue(newPostsCheckDue(listOf(null), 0L))
        assertFalse(newPostsCheckDue(listOf(0L, 2 * hours, null), 4 * hours))
        assertTrue(newPostsCheckDue(listOf(0L, 2 * hours), 5 * hours))
    }

    @Test fun `a refresh stamps failures as attempts and opening Followed clears only the posts it showed`() = runTest {
        val repository = CreatorFollowsRepository(InMemorySettingsRepository())
        val creators = listOf("1", "2").map { CreatorProfile(SourceKey.PIXIV, "Artist $it", it, uploadsQuery = "user:$it") }
        creators.forEach { repository.follow(it, listOf(post("old"))) }
        val (checked, failed) = repository.observe().first()
        repository.recordChecks(mapOf(checked.membershipId to CheckResult(listOf(post("new"), post("old")), 42L), failed.membershipId to null), 42L)
        val (afterChecked, afterFailed) = repository.observe().first()
        assertEquals(1, afterChecked.marks.newPostCount)
        assertEquals(42L, afterChecked.marks.checkedAtEpochMs)
        assertEquals(null, afterFailed.marks.checkedAtEpochMs)
        assertEquals(42L, afterFailed.attemptedAtEpochMs)

        repository.recordChecks(repository.observe().first().associate { it.membershipId to CheckResult(listOf(post("new"), post("old")), 43L) }, 43L)
        assertEquals(listOf(1, 1), repository.observe().first().map { it.marks.newPostCount })
        repository.markSeen(emptySet())
        assertEquals(listOf(1, 1), repository.observe().first().map { it.marks.newPostCount })
        repository.markSeen(setOf(PostId(SourceKey.PIXIV, "new")))
        assertEquals(listOf(0, 0), repository.observe().first().map { it.marks.newPostCount })
    }

    private fun post(id: String) = requireNotNull(PostStorageCodec.decode(PostStorageRecord(source = "PIXIV", sourcePostId = id)))
}
