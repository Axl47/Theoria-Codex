package com.theoriacodex.app.post

import com.theoriacodex.app.related.LikeToggleOutcome
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PostMutationViewModelTest {
    @Test fun `Like retains its captured profile and sends a completion only after commit`() = runTest {
        val settings = InMemorySettingsRepository()
        val first = settings.addRecommendationProfile("First")
        val second = settings.addRecommendationProfile("Second")
        val release = CompletableDeferred<Unit>()
        val committed = mutableListOf<String>()
        val owner = PostMutationViewModel(settings, { profile, _, _ ->
            release.await()
            committed += profile.profileId
            LikeToggleOutcome.LIKED
        }, this, StandardTestDispatcher(testScheduler))
        val outcomes = mutableListOf<LikeToggleOutcome>()
        owner.like(first, testPost()) { outcome ->
            assertEquals(mapOf(testPost().id to true), owner.likeTargets.value[first.profileId])
            outcomes += outcome
        }
        runCurrent()
        assertTrue(outcomes.isEmpty())
        assertEquals(mapOf(first.profileId to mapOf(testPost().id to true)), owner.likeTargets.value)
        settings.setActiveProfile(second.profileId)
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(first.profileId), committed)
        assertEquals(listOf(LikeToggleOutcome.LIKED), outcomes)
        assertTrue(owner.likeTargets.value.isEmpty())
        assertTrue(owner.feedback.notices.value.isEmpty())
    }

    @Test fun `a Like hands the store every tag the post teaches, in the post's order (ADR 0088)`() = runTest {
        val settings = InMemorySettingsRepository()
        val tags = (1..60).map { "tag_%02d".format((it * 37) % 60 + 1) }
        val post = testPost(source = SourceKey.GELBOORU, canonicalTags = tags + tags[0])
        val stored = mutableListOf<List<String>>()
        val owner = PostMutationViewModel(settings, { _, _, given ->
            stored += given
            LikeToggleOutcome.LIKED
        }, this, StandardTestDispatcher(testScheduler))
        owner.like(settings.observeSettings().first().recommendationProfiles.first(), post)
        advanceUntilIdle()
        assertEquals(listOf(tags), stored)
    }

    @Test fun `failed Like and favorite mutations retain feedback until acknowledged`() = runTest {
        val stored = InMemorySettingsRepository()
        val settings = object : SettingsRepository by stored {
            override suspend fun addFavoriteTag(profileId: String, source: SourceKey, tags: List<String>, name: String?): Boolean =
                error("disk unavailable")
        }
        val owner = PostMutationViewModel(settings, { _, _, _ -> error("Room unavailable") },
            this, StandardTestDispatcher(testScheduler))
        owner.like(stored.observeSettings().first().recommendationProfiles.first(), testPost()) { error("No commit occurred") }
        owner.favorite("profile-main", SourceKey.PIXIV, listOf("tag"), true)
        advanceUntilIdle()
        assertTrue(owner.likeTargets.value.isEmpty())
        val notices = owner.feedback.notices.value
        assertEquals(2, notices.size)
        notices.forEach { owner.feedback.acknowledge(it.id) }
        assertTrue(owner.feedback.notices.value.isEmpty())
    }

    @Test fun `a tapped like holds the state asked for from the tap until the stored likes agree (ADR 0341)`() = runTest {
        val settings = InMemorySettingsRepository()
        val profile = settings.observeSettings().first().recommendationProfiles.first()
        val other = testPost(sourcePostId = "other")
        val release = CompletableDeferred<Unit>()
        val owner = PostMutationViewModel(settings, { _, post, _ ->
            release.await()
            if (post.id == other.id) LikeToggleOutcome.UNLIKED else LikeToggleOutcome.LIKED
        }, this, StandardTestDispatcher(testScheduler))
        owner.settleLikes(profile.profileId, setOf(other.id))
        owner.like(profile, other)
        owner.like(profile, testPost())
        assertEquals(mapOf(other.id to false, testPost().id to true), owner.likeTargets.value[profile.profileId])

        release.complete(Unit)
        runCurrent()
        assertEquals(mapOf(other.id to false, testPost().id to true), owner.likeTargets.value[profile.profileId])
        owner.settleLikes(profile.profileId, setOf(testPost().id))
        assertTrue(owner.likeTargets.value.isEmpty())
    }

    @Test fun `a second tap owns the post's target, a commit shows what was written, and an unconfirmed one times out (ADR 0341)`() = runTest {
        val settings = InMemorySettingsRepository()
        val profile = settings.observeSettings().first().recommendationProfiles.first()
        val pending = List(3) { CompletableDeferred<LikeToggleOutcome>() }
        val writes = ArrayDeque(pending)
        val owner = PostMutationViewModel(settings, { _, _, _ -> writes.removeFirst().await() }, this, StandardTestDispatcher(testScheduler))
        owner.settleLikes(profile.profileId, emptySet())
        owner.like(profile, testPost())
        owner.like(profile, testPost())
        assertEquals(mapOf(testPost().id to false), owner.likeTargets.value[profile.profileId])

        runCurrent()
        pending[0].completeExceptionally(IllegalStateException("Room unavailable"))
        runCurrent()
        assertEquals(mapOf(testPost().id to false), owner.likeTargets.value[profile.profileId])
        pending[1].complete(LikeToggleOutcome.LIKED)
        runCurrent()
        assertEquals(mapOf(testPost().id to true), owner.likeTargets.value[profile.profileId])
        owner.settleLikes(profile.profileId, setOf(testPost().id))
        assertTrue(owner.likeTargets.value.isEmpty())

        owner.like(profile, testPost())
        runCurrent()
        pending[2].complete(LikeToggleOutcome.UNLIKED)
        runCurrent()
        assertEquals(mapOf(testPost().id to false), owner.likeTargets.value[profile.profileId])
        advanceTimeBy(LIKE_TARGET_TIMEOUT_MS + 1)
        assertTrue(owner.likeTargets.value.isEmpty())
    }
}
