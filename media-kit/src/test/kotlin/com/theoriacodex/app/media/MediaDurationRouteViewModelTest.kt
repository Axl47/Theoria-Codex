package com.theoriacodex.app.media

import com.theoriacodex.app.testing.animatedTestPost
import com.theoriacodex.data.repository.InMemoryMediaDurationRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaDurationRouteViewModelTest {
    @Test
    fun `background setting off does no acquisition while player publication stays separate`() = runTest {
        var acquisitionCount = 0
        val coordinator = coordinator {
            acquisitionCount += 1
            MediaDurationState.Known(4_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "search-test", backgroundScope)
        val post = animatedTestPost(sourcePostId = "post")

        owner.synchronize("query", listOf(post), resolveInBackground = false)
        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        runCurrent()

        assertEquals(0, acquisitionCount)
        assertFalse(coordinator.states.value.containsKey(mediaDurationKey(post)))

        owner.publishPlayerDuration(post, 3_500L)
        runCurrent()

        assertEquals(0, acquisitionCount)
        assertEquals(
            MediaDurationState.Known(3_500L, MediaDurationProvenance.ACTIVE_PLAYER),
            coordinator.states.value[mediaDurationKey(post)],
        )
        assertEquals(null, post.durationMs)
        coordinator.close()
    }

    @Test
    fun `nearby posts resolve with background resolution off and others stay idle (ADR 0104)`() = runTest {
        val requested = mutableListOf<String>()
        val coordinator = coordinator { post ->
            requested += post.id.sourcePostId
            MediaDurationState.Known(7_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "viewer-test", backgroundScope)
        val near = animatedTestPost(sourcePostId = "near")
        val alsoNear = animatedTestPost(sourcePostId = "also near")
        val far = animatedTestPost(sourcePostId = "far")

        owner.onNearbyPostsChanged(setOf(near.id, alsoNear.id))
        owner.synchronize("session", listOf(near, alsoNear, far), resolveInBackground = false)
        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        runCurrent()

        assertEquals(setOf("near", "also near"), requested.toSet())
        assertEquals(7_000L, (owner.observeState(near).first() as MediaDurationState.Known).durationMs)
        coordinator.close()
    }

    @Test
    fun `active filter resolves loaded posts without rewriting them (ADR 0104)`() = runTest {
        val requested = mutableListOf<String>()
        val coordinator = coordinator { post ->
            requested += post.id.sourcePostId
            MediaDurationState.Known(6_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "filter-test", backgroundScope)
        val post = animatedTestPost(sourcePostId = "filtered")

        owner.synchronize("query", listOf(post), resolveInBackground = false)
        owner.onFilterChanged(true)
        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        runCurrent()

        assertEquals(listOf("filtered"), requested)
        assertTrue(coordinator.states.value[mediaDurationKey(post)] is MediaDurationState.Known)
        assertEquals(null, post.durationMs)
        coordinator.close()
    }

    @Test
    fun `visibility reported before snapshot synchronization is not lost`() = runTest {
        val requested = mutableListOf<String>()
        val coordinator = coordinator { post ->
            requested += post.id.sourcePostId
            MediaDurationState.Known(5_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "visibility-test", backgroundScope)
        val post = animatedTestPost(sourcePostId = "visible")

        owner.onPostVisibilityChanged(post, visible = true)
        owner.synchronize("query", listOf(post), resolveInBackground = true)
        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = false)
        runCurrent()
        assertTrue(requested.isEmpty())

        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        runCurrent()

        assertEquals(listOf("visible"), requested)
        assertTrue(coordinator.states.value[mediaDurationKey(post)] is MediaDurationState.Known)
        coordinator.close()
    }

    @Test
    fun `cached viewport changes reuse the post snapshot and schedule no duration work`() = runTest {
        val traces = DemandCountingTraceRecorder()
        val coordinator = coordinator(traceRecorder = traces) {
            MediaDurationState.Known(5_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        var keyComputations = 0
        val owner = MediaDurationRouteViewModel(
            coordinator = coordinator,
            routeName = "cached-scroll-test",
            coroutineScope = backgroundScope,
            keyFactory = { post ->
                keyComputations += 1
                mediaDurationKey(post)
            },
        )
        val posts = List(120) { index -> animatedTestPost(sourcePostId = "post-$index") }

        owner.synchronize("query", posts, resolveInBackground = false)
        assertEquals(0, keyComputations)
        runCurrent()
        assertEquals(120, keyComputations)

        repeat(3) {
            posts.forEach { post ->
                owner.onPostVisibilityChanged(post, visible = true)
                owner.onPostVisibilityChanged(post, visible = false)
            }
        }
        owner.synchronize("query", posts, resolveInBackground = false)
        runCurrent()

        assertEquals(120, keyComputations)
        assertEquals(0, traces.demands)
        coordinator.close()
    }

    @Test
    fun `known metadata ignores later player duration publication`() = runTest {
        val traces = DemandCountingTraceRecorder()
        val coordinator = coordinator(traceRecorder = traces) {
            MediaDurationState.Known(5_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "known-player-test", backgroundScope)
        val post = animatedTestPost(sourcePostId = "known-player")
        val key = mediaDurationKey(post)
        coordinator.publishKnown(key, 5_000L, MediaDurationProvenance.CONTAINER_PROBE)
        owner.synchronize("query", listOf(post), resolveInBackground = false)
        runCurrent()
        val publicationsBeforePlayer = traces.publications

        owner.publishPlayerDuration(post, 5_100L)
        runCurrent()

        assertEquals(publicationsBeforePlayer, traces.publications)
        assertEquals(
            MediaDurationState.Known(5_000L, MediaDurationProvenance.CONTAINER_PROBE),
            coordinator.states.value[key],
        )
        coordinator.close()
    }

    @Test
    fun `a player withdraws only the length it shared, from memory and storage, so the next player's length is shared (ADR 0238)`() = runTest {
        val repository = InMemoryMediaDurationRepository()
        val coordinator = MediaDurationCoordinator(
            acquirer = MediaDurationAcquirer { MediaDurationState.Pending },
            durationRepository = repository,
            parentScope = this,
            traceRecorder = NoOpMediaDurationTraceRecorder,
        )
        val owner = MediaDurationRouteViewModel(coordinator, "withdraw-test", backgroundScope)
        val post = animatedTestPost(sourcePostId = "withdrawn")
        val key = mediaDurationKey(post)
        val replacement = MediaDurationState.Known(6_000L, MediaDurationProvenance.ACTIVE_PLAYER)

        owner.publishPlayerDuration(post, 4_000L)
        owner.withdrawPlayerDuration(post, 4_000L)
        owner.publishPlayerDuration(post, 6_000L)
        owner.withdrawPlayerDuration(post, 4_000L)
        runCurrent()

        assertEquals(replacement, coordinator.states.value[key])
        assertEquals(replacement.toStoredState(), repository.get(key.toStoredKey()))

        owner.withdrawPlayerDuration(post, 6_000L)
        runCurrent()

        assertFalse(coordinator.states.value.containsKey(key))
        assertNull(repository.get(key.toStoredKey()))
        coordinator.close()
    }

    @Test
    fun `a feed-supplied duration answers from the post without lookup or storage (ADR 0104)`() = runTest {
        var acquisitions = 0
        val coordinator = coordinator {
            acquisitions += 1
            MediaDurationState.Known(1_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "provider-test", backgroundScope)
        val post = animatedTestPost(sourcePostId = "provider", durationMs = 6_000L)

        owner.synchronize("query", listOf(post), resolveInBackground = true)
        owner.onFilterChanged(true)
        owner.onNearbyPostsChanged(setOf(post.id))
        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        owner.publishPlayerDuration(post, 6_100L)
        coordinator.submit(post, DurationDemand("direct", mediaDurationKey(post), DurationDemandPriority.VISIBLE))
        runCurrent()

        assertEquals(
            MediaDurationState.Known(6_000L, MediaDurationProvenance.PROVIDER),
            owner.observeState(post).first(),
        )
        assertEquals(0, acquisitions)
        assertTrue(coordinator.states.value.isEmpty())
        coordinator.close()
    }

    @Test
    fun `same identity append submits only the new duration candidate`() = runTest {
        val traces = DemandCountingTraceRecorder()
        val coordinator = coordinator(
            traceRecorder = traces,
        ) { MediaDurationState.Known(5_000L, MediaDurationProvenance.CONTAINER_PROBE) }
        var keyComputations = 0
        val owner = MediaDurationRouteViewModel(
            coordinator = coordinator,
            routeName = "append-test",
            coroutineScope = backgroundScope,
            keyFactory = { post ->
                keyComputations += 1
                mediaDurationKey(post)
            },
        )
        val first = animatedTestPost(sourcePostId = "first")
        val second = animatedTestPost(sourcePostId = "second")

        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        owner.synchronize("query", listOf(first), resolveInBackground = true)
        runCurrent()
        owner.synchronize("query", listOf(first, second), resolveInBackground = true)
        runCurrent()

        assertEquals(2, traces.demands)
        assertEquals(2, keyComputations)
        coordinator.close()
    }

    @Test
    fun `superseded feed snapshot never publishes stale demand`() = runTest {
        val requested = mutableListOf<String>()
        val coordinator = coordinator { post ->
            requested += post.id.sourcePostId
            MediaDurationState.Known(5_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "superseded-test", backgroundScope)
        val stale = animatedTestPost(sourcePostId = "stale")
        val current = animatedTestPost(sourcePostId = "current")

        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        owner.synchronize("stale-query", listOf(stale), resolveInBackground = true)
        owner.synchronize("current-query", listOf(current), resolveInBackground = true)
        runCurrent()

        assertEquals(listOf("current"), requested)
        assertFalse(coordinator.states.value.containsKey(mediaDurationKey(stale)))
        assertTrue(coordinator.states.value.containsKey(mediaDurationKey(current)))
        coordinator.close()
    }

    @Test
    fun `routine badge state stays per post while inactive route maps remain empty`() = runTest {
        val coordinator = coordinator {
            MediaDurationState.Known(5_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val searchOwner = MediaDurationRouteViewModel(coordinator, "search-state", backgroundScope)
        val creatorOwner = MediaDurationRouteViewModel(coordinator, "creator-state", backgroundScope)
        val searchPost = animatedTestPost(sourcePostId = "search")
        val creatorPost = animatedTestPost(sourcePostId = "creator")

        searchOwner.synchronize("query", listOf(searchPost), resolveInBackground = false)
        creatorOwner.synchronize("creator", listOf(creatorPost), resolveInBackground = false)
        runCurrent()
        creatorOwner.publishPlayerDuration(creatorPost, 5_000L)
        runCurrent()

        assertSame(MediaDurationStates.EMPTY, searchOwner.states.value)
        assertSame(MediaDurationStates.EMPTY, creatorOwner.states.value)
        assertEquals(null, searchOwner.observeState(searchPost).first())
        assertEquals(
            MediaDurationState.Known(5_000L, MediaDurationProvenance.ACTIVE_PLAYER),
            creatorOwner.observeState(creatorPost).first(),
        )
        coordinator.close()
    }

    @Test
    fun `removing a post from the same identity cancels its stale demand`() = runTest {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val coordinator = coordinator {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val owner = MediaDurationRouteViewModel(coordinator, "removal-test", backgroundScope)
        val post = animatedTestPost(sourcePostId = "removed")

        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        owner.synchronize("query", listOf(post), resolveInBackground = true)
        runCurrent()
        started.await()
        owner.synchronize("query", emptyList(), resolveInBackground = true)
        runCurrent()
        cancelled.await()

        assertFalse(coordinator.states.value.containsKey(mediaDurationKey(post)))
        coordinator.close()
    }

    @Test
    fun `leaving the duration filter cancels visible work when background resolution is off`() =
        runTest {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val coordinator = coordinator {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            val owner = MediaDurationRouteViewModel(coordinator, "filter-release-test", backgroundScope)
            val post = animatedTestPost(sourcePostId = "visible")

            owner.onFilterChanged(true)
            owner.onPostVisibilityChanged(post, visible = true)
            owner.synchronize("query", listOf(post), resolveInBackground = false)
            owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
            runCurrent()
            started.await()
            owner.onFilterChanged(false)
            runCurrent()
            cancelled.await()

            assertFalse(coordinator.states.value.containsKey(mediaDurationKey(post)))
            coordinator.close()
        }

    @Test
    fun `identity replacement cancels stale work and admits the fresh post`() = runTest {
        val oldStarted = CompletableDeferred<Unit>()
        val oldRelease = CompletableDeferred<Unit>()
        val oldPost = animatedTestPost(sourcePostId = "old")
        val freshPost = animatedTestPost(sourcePostId = "fresh")
        val coordinator = coordinator { post ->
            if (post.id == oldPost.id) {
                oldStarted.complete(Unit)
                oldRelease.await()
            }
            MediaDurationState.Known(7_000L, MediaDurationProvenance.CONTAINER_PROBE)
        }
        val owner = MediaDurationRouteViewModel(coordinator, "identity-test", backgroundScope)

        owner.onEnvironmentChanged(lifecycleStarted = true, scrollIdle = true)
        owner.synchronize("old-query", listOf(oldPost), resolveInBackground = true)
        runCurrent()
        oldStarted.await()
        owner.synchronize("fresh-query", listOf(freshPost), resolveInBackground = true)
        runCurrent()
        oldRelease.complete(Unit)
        runCurrent()

        assertFalse(coordinator.states.value.containsKey(mediaDurationKey(oldPost)))
        assertTrue(coordinator.states.value[mediaDurationKey(freshPost)] is MediaDurationState.Known)
        coordinator.close()
    }

    private fun kotlinx.coroutines.test.TestScope.coordinator(
        traceRecorder: MediaDurationTraceRecorder = NoOpMediaDurationTraceRecorder,
        acquirer: suspend (com.theoriacodex.domain.model.Post) -> MediaDurationState,
    ): MediaDurationCoordinator {
        return MediaDurationCoordinator(
            acquirer = MediaDurationAcquirer(acquirer),
            parentScope = this,
            traceRecorder = traceRecorder,
        )
    }

    private class DemandCountingTraceRecorder : MediaDurationTraceRecorder {
        var demands: Int = 0
        var publications: Int = 0

        override fun record(event: DurationTraceEvent) {
            when (event) {
                DurationTraceEvent.Demand -> demands += 1
                DurationTraceEvent.Publication -> publications += 1
                else -> Unit
            }
        }
    }
}
