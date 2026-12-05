package com.theoriacodex.app.media

import com.theoriacodex.app.testing.animatedTestPost
import com.theoriacodex.data.repository.InMemoryMediaDurationRepository
import com.theoriacodex.data.repository.MediaDurationRepository
import com.theoriacodex.data.repository.StoredMediaDurationKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaDurationWithdrawalTest {
    private val rejected = MediaDurationState.Known(4_000L, MediaDurationProvenance.ACTIVE_PLAYER)

    private fun coordinator(scope: CoroutineScope, repository: MediaDurationRepository, maxRetainedStates: Int = 16) = MediaDurationCoordinator(
        acquirer = MediaDurationAcquirer { MediaDurationState.Pending },
        durationRepository = repository,
        parentScope = scope,
        maxRetainedStates = maxRetainedStates,
        traceRecorder = NoOpMediaDurationTraceRecorder,
    )

    @Test
    fun `a withdrawal clears a stored player length memory already let go of, and never deletes another length stored in its place (ADR 0238)`() = runTest {
        val repository = InMemoryMediaDurationRepository()
        val coordinator = coordinator(this, repository, maxRetainedStates = 1)
        val key = mediaDurationKey(animatedTestPost(sourcePostId = "evicted"))
        val replaced = mediaDurationKey(animatedTestPost(sourcePostId = "replaced"))
        val replacement = checkNotNull(MediaDurationState.Known(6_000L, MediaDurationProvenance.ACTIVE_PLAYER).toStoredState())

        coordinator.publishKnown(key, rejected.durationMs, rejected.provenance)
        coordinator.publishKnown(replaced, rejected.durationMs, rejected.provenance)
        repository.put(replaced.toStoredKey(), replacement)
        assertFalse(coordinator.states.value.containsKey(key))

        coordinator.withdrawKnown(key, rejected.durationMs, rejected.provenance)
        coordinator.withdrawKnown(replaced, rejected.durationMs, rejected.provenance)

        assertNull(repository.get(key.toStoredKey()))
        assertEquals(replacement, repository.get(replaced.toStoredKey()))
        coordinator.close()
    }

    @Test
    fun `a stored length read before its withdrawal is not put back in memory after it (ADR 0238)`() = runTest {
        val post = animatedTestPost(sourcePostId = "stale")
        val key = mediaDurationKey(post)
        val backing = InMemoryMediaDurationRepository().apply { put(key.toStoredKey(), checkNotNull(rejected.toStoredState())) }
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = object : MediaDurationRepository by backing {
            override suspend fun get(key: StoredMediaDurationKey) = backing.get(key).also {
                reading.complete(Unit)
                release.await()
            }
        }
        val coordinator = coordinator(this, slow)

        val submit = launch { coordinator.submit(post, DurationDemand(identity = "viewer", key = key, priority = DurationDemandPriority.VISIBLE)) }
        reading.await()
        coordinator.withdrawKnown(key, rejected.durationMs, rejected.provenance)
        release.complete(Unit)
        submit.join()
        runCurrent()

        assertNotEquals(rejected, coordinator.states.value[key])
        assertNull(backing.get(key.toStoredKey()))
        coordinator.close()
    }

    @Test
    fun `a player withdraws only a length it published itself, so one another player shared stays (ADR 0238)`() = runTest {
        val repository = InMemoryMediaDurationRepository()
        val coordinator = coordinator(this, repository)
        val earlier = MediaDurationRouteViewModel(coordinator, "earlier-route", backgroundScope)
        val later = MediaDurationRouteViewModel(coordinator, "later-route", backgroundScope)
        val post = animatedTestPost(sourcePostId = "shared")
        val key = mediaDurationKey(post)

        earlier.publishPlayerDuration(post, rejected.durationMs)
        runCurrent()
        later.publishPlayerDuration(post, rejected.durationMs)
        later.withdrawPlayerDuration(post, rejected.durationMs)
        runCurrent()

        assertEquals(rejected, coordinator.states.value[key])
        assertEquals(rejected.toStoredState(), repository.get(key.toStoredKey()))
        coordinator.close()
    }
}
