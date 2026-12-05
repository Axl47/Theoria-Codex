package com.theoriacodex.app.media

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.data.repository.InMemoryMediaDurationRepository
import com.theoriacodex.data.repository.MediaDurationRepository
import com.theoriacodex.data.repository.StoredMediaDurationKey
import com.theoriacodex.data.repository.StoredMediaDurationState
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaDurationCoordinatorTest {
    @Test
    fun `background demand waits for started idle environment`() = runTest {
        var acquisitions = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                acquisitions += 1
                known(4_000L)
            },
        )
        val post = post("background")
        val key = key(post)

        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = false)
        coordinator.submit(post, demand("search", key, DurationDemandPriority.BACKGROUND_IDLE))
        runCurrent()
        assertEquals(0, acquisitions)
        assertEquals(MediaDurationState.Pending, coordinator.states.value[key])

        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        runCurrent()
        assertEquals(1, acquisitions)
        assertEquals(known(4_000L), coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `active scrolling pauses visible work and idle resumes it`() = runTest {
        var acquisitions = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                acquisitions += 1
                known(4_000L)
            },
        )
        val post = post("visible-scroll")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = false)

        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        assertEquals(0, acquisitions)
        assertEquals(MediaDurationState.Pending, coordinator.states.value[key])

        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        runCurrent()
        assertEquals(1, acquisitions)
        assertEquals(known(4_000L), coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `scroll start cancels active visible work and requeues it for idle`() = runTest {
        val firstStarted = CompletableDeferred<Unit>()
        val firstCancelled = CompletableDeferred<Unit>()
        var attempts = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                attempts += 1
                if (attempts == 1) {
                    firstStarted.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        firstCancelled.complete(Unit)
                    }
                }
                known(4_000L)
            },
        )
        val post = post("active-visible-scroll")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        firstStarted.await()

        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = false)
        runCurrent()
        firstCancelled.await()
        assertEquals(MediaDurationState.Pending, coordinator.states.value[key])

        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(known(4_000L), coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `scroll start leaves active filter work running`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                attempts += 1
                started.complete(Unit)
                release.await()
                known(4_000L)
            },
        )
        val post = post("filter-scroll")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        coordinator.submit(post, demand("search", key, DurationDemandPriority.ACTIVE_FILTER))
        runCurrent()
        started.await()

        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = false)
        runCurrent()
        release.complete(Unit)
        runCurrent()

        assertEquals(1, attempts)
        assertEquals(known(4_000L), coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `same fingerprint shares one job and one remaining consumer keeps it alive (ADR 0104)`() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<MediaDurationState>()
        var acquisitions = 0
        var cancelled = false
        val coordinator = coordinator(
            scope = this,
            maxConcurrentWork = 4,
            acquirer = MediaDurationAcquirer {
                acquisitions += 1
                started.complete(Unit)
                try {
                    finish.await()
                } catch (cancellation: CancellationException) {
                    cancelled = true
                    throw cancellation
                }
            },
        )
        val post = post("shared")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)

        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        started.await()
        coordinator.submit(post, demand("creator", key, DurationDemandPriority.NEAR_VIEWPORT))
        coordinator.releaseIdentity("search")
        runCurrent()

        finish.complete(known(9_000L))
        runCurrent()
        assertEquals(known(9_000L), coordinator.states.value[key])
        assertEquals(1, acquisitions)
        assertFalse(cancelled)
        coordinator.close()
    }

    @Test
    fun `last consumer release cancels active work and removes pending state (ADR 0104)`() = runTest {
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            },
        )
        val post = post("cancel")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        started.await()

        coordinator.releaseIdentity("search")
        runCurrent()
        cancelled.await()
        assertNull(coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `visible demand preempts background and background resumes afterward`() = runTest {
        val order = mutableListOf<String>()
        val backgroundStarted = CompletableDeferred<Unit>()
        var backgroundAttempts = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer { post ->
                order += post.id.sourcePostId
                if (post.id.sourcePostId == "background" && backgroundAttempts++ == 0) {
                    backgroundStarted.complete(Unit)
                    awaitCancellation()
                }
                known(if (post.id.sourcePostId == "visible") 2_000L else 8_000L)
            },
        )
        val background = post("background")
        val visible = post("visible")
        val backgroundKey = key(background)
        val visibleKey = key(visible)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        coordinator.submit(
            background,
            demand("search", backgroundKey, DurationDemandPriority.BACKGROUND_IDLE),
        )
        runCurrent()
        backgroundStarted.await()

        coordinator.submit(visible, demand("search", visibleKey, DurationDemandPriority.VISIBLE))
        runCurrent()

        assertEquals(listOf("background", "visible", "background"), order)
        assertEquals(known(2_000L), coordinator.states.value[visibleKey])
        assertEquals(known(8_000L), coordinator.states.value[backgroundKey])
        coordinator.close()
    }

    @Test
    fun `terminal state and player publication do not restart acquisition (ADR 0104)`() = runTest {
        var acquisitions = 0
        val traces = RecordingTraceRecorder()
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                acquisitions += 1
                known(5_000L)
            },
            traceRecorder = traces,
        )
        val post = post("terminal")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        assertEquals(1, acquisitions)

        coordinator.submit(post, demand("creator", key, DurationDemandPriority.VISIBLE))
        coordinator.publishKnown(key, 6_000L, MediaDurationProvenance.ACTIVE_PLAYER)
        runCurrent()

        assertEquals(1, acquisitions)
        assertEquals(
            MediaDurationState.Known(6_000L, MediaDurationProvenance.ACTIVE_PLAYER),
            coordinator.states.value[key],
        )
        assertEquals(1, traces.workloadStarts)
        assertEquals(1, traces.workloadFinishes)
        assertEquals(2, traces.publications)
        assertEquals(1, traces.settled)
        coordinator.close()
    }

    @Test
    fun `same duration with different provenance does not republish metadata`() = runTest {
        val traces = RecordingTraceRecorder()
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer { known(1_000L) },
            traceRecorder = traces,
        )
        val key = key(post("player"))

        coordinator.publishKnown(key, 6_000L, MediaDurationProvenance.PROVIDER)
        coordinator.publishKnown(key, 6_000L, MediaDurationProvenance.ACTIVE_PLAYER)

        assertEquals(1, traces.publications)
        assertEquals(
            MediaDurationState.Known(6_000L, MediaDurationProvenance.PROVIDER),
            coordinator.states.value[key],
        )
        coordinator.close()
    }

    @Test
    fun `a one-slot coordinator executes at most one acquisition at a time`() = runTest {
        val releaseFirst = CompletableDeferred<Unit>()
        var active = 0
        var maximumActive = 0
        var completed = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer { post ->
                active += 1
                maximumActive = maxOf(maximumActive, active)
                if (post.id.sourcePostId == "first") releaseFirst.await()
                active -= 1
                completed += 1
                known(3_000L)
            },
        )
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        listOf("first", "second", "third").forEach { id ->
            val post = post(id)
            coordinator.submit(post, demand("search", key(post), DurationDemandPriority.VISIBLE))
        }
        runCurrent()
        assertEquals(1, maximumActive)
        assertEquals(0, completed)

        releaseFirst.complete(Unit)
        runCurrent()
        assertEquals(1, maximumActive)
        assertEquals(3, completed)
        coordinator.close()
    }

    @Test
    fun `an answer that needs no work never queues (ADR 0104)`() = runTest {
        var acquisitions = 0
        val unsupported = MediaDurationState.Unsupported(MediaDurationUnsupportedReason.NO_AUTHORITATIVE_MEDIA)
        val coordinator = coordinator(
            scope = this,
            acquirer = object : MediaDurationAcquirer {
                override suspend fun acquire(post: Post): MediaDurationState {
                    acquisitions += 1
                    return known(1_000L)
                }

                override fun settleWithoutWork(post: Post) = unsupported
            },
        )
        val post = post("gif")

        coordinator.submit(post, demand("search", key(post), DurationDemandPriority.ACTIVE_FILTER))

        assertEquals(unsupported, coordinator.states.value[key(post)])
        assertEquals(0, acquisitions)
        coordinator.close()
    }

    @Test
    fun `a saturated source waits without holding up another source`() = runTest {
        val started = mutableListOf<String>()
        val release = CompletableDeferred<Unit>()
        val coordinator = MediaDurationCoordinator(
            acquirer = MediaDurationAcquirer { post ->
                started += post.id.sourcePostId
                release.await()
                known(1_000L)
            },
            parentScope = this,
            maxConcurrentWork = 8,
            maxConcurrentForSource = { source -> if (source == SourceKey.HITOMI) 1 else 2 },
            traceRecorder = NoOpMediaDurationTraceRecorder,
        )
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        val hitomi = listOf(post("slow-1"), post("slow-2"))
        val gelbooru = post("fast").let { it.copy(id = PostId(SourceKey.GELBOORU, "fast")) }
        (hitomi + gelbooru).forEach { candidate ->
            coordinator.submit(candidate, demand("search", key(candidate), DurationDemandPriority.ACTIVE_FILTER))
        }
        runCurrent()

        assertEquals(listOf("slow-1", "fast"), started)

        release.complete(Unit)
        runCurrent()
        assertEquals(listOf("slow-1", "fast", "slow-2"), started)
        coordinator.close()
    }

    @Test
    fun `durable known state bypasses acquisition and publishes into memory`() = runTest {
        val repository = InMemoryMediaDurationRepository()
        val post = post("persisted")
        val key = key(post)
        repository.put(
            key.toStoredKey(),
            StoredMediaDurationState.Known(11_000L, MediaDurationProvenance.PROVIDER.name),
        )
        var acquisitions = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                acquisitions += 1
                known(1_000L)
            },
            durationRepository = repository,
        )
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)

        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()

        assertEquals(0, acquisitions)
        assertEquals(
            MediaDurationState.Known(11_000L, MediaDurationProvenance.PROVIDER),
            coordinator.states.value[key],
        )
        coordinator.close()
    }

    @Test
    fun `acquired state persists and a new coordinator reuses it`() = runTest {
        val repository = InMemoryMediaDurationRepository()
        val post = post("relaunch")
        val key = key(post)
        val first = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer { known(13_000L) },
            durationRepository = repository,
        )
        first.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        first.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        first.close()

        var reacquisitions = 0
        val second = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                reacquisitions += 1
                known(1_000L)
            },
            durationRepository = repository,
        )
        second.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        second.submit(post, demand("creator", key, DurationDemandPriority.VISIBLE))
        runCurrent()

        assertEquals(0, reacquisitions)
        assertEquals(known(13_000L), second.states.value[key])
        second.close()
    }

    @Test
    fun `stored no-media verdict is re-derived after a source gains a resolver (ADR 0104)`() = runTest {
        val repository = InMemoryMediaDurationRepository()
        val post = post("ugoira")
        val key = key(post)
        repository.put(
            key.toStoredKey(),
            MediaDurationState.Unsupported(MediaDurationUnsupportedReason.NO_AUTHORITATIVE_MEDIA).toStoredState()!!,
        )
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer { known(2_000L) },
            durationRepository = repository,
        )
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        coordinator.submit(post, demand("search", key, DurationDemandPriority.ACTIVE_FILTER))
        runCurrent()

        assertEquals(known(2_000L), coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `a failed lookup is not retried by new demand until the retry time (ADR 0104)`() = runTest {
        var now = 0L
        var acquisitions = 0
        val coordinator = coordinator(
            scope = this,
            acquirer = MediaDurationAcquirer {
                acquisitions += 1
                if (acquisitions == 1) throw IOException("offline") else known(4_000L)
            },
            clock = { now },
        )
        val post = post("retry")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()

        now = DEFAULT_DURATION_RETRY_DELAY_MS - 1
        coordinator.submit(post, demand("creator", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        assertEquals(1, acquisitions)

        now += 1
        coordinator.submit(post, demand("viewer", key, DurationDemandPriority.VISIBLE))
        runCurrent()
        assertEquals(2, acquisitions)
        assertEquals(known(4_000L), coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `a duration that cannot be read or stored is still published (ADR 0104)`() = runTest {
        val refusing = object : MediaDurationRepository {
            override suspend fun get(key: StoredMediaDurationKey): StoredMediaDurationState? =
                throw IOException("disk unreadable")
            override suspend fun put(key: StoredMediaDurationKey, state: StoredMediaDurationState) =
                throw IOException("disk full")
            override suspend fun deleteIfUnchanged(key: StoredMediaDurationKey, expected: StoredMediaDurationState) =
                throw IOException("disk full")
        }
        val coordinator = coordinator(scope = this, acquirer = MediaDurationAcquirer { known(7_000L) }, durationRepository = refusing)
        val post = post("unstored")
        val key = key(post)
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)

        coordinator.submit(post, demand("search", key, DurationDemandPriority.VISIBLE))
        runCurrent()

        assertEquals(known(7_000L), coordinator.states.value[key])
        coordinator.close()
    }

    @Test
    fun `pixiv lookups run two at a time while another source is not held to two (ADR 0104)`() = runTest {
        val started = mutableListOf<SourceKey>()
        val coordinator = MediaDurationCoordinator(
            acquirer = MediaDurationAcquirer { post ->
                started += post.id.source
                awaitCancellation()
            },
            parentScope = this,
            maxConcurrentWork = 8,
            traceRecorder = NoOpMediaDurationTraceRecorder,
        )
        coordinator.updateEnvironment("environment", lifecycleStarted = true, scrollIdle = true)
        val posts = (1..3).map { post("pixiv-$it").copy(id = PostId(SourceKey.PIXIV, "pixiv-$it")) } + (1..3).map { post("hitomi-$it") }

        posts.forEach { post -> coordinator.submit(post, demand("search", key(post), DurationDemandPriority.VISIBLE)) }
        runCurrent()

        assertEquals(mapOf(SourceKey.PIXIV to 2, SourceKey.HITOMI to 3), started.groupingBy { it }.eachCount())
        coordinator.close()
    }

    private fun coordinator(
        scope: CoroutineScope,
        acquirer: MediaDurationAcquirer,
        durationRepository: MediaDurationRepository? = null,
        traceRecorder: MediaDurationTraceRecorder = NoOpMediaDurationTraceRecorder,
        clock: () -> Long = System::currentTimeMillis,
        maxConcurrentWork: Int = 1,
    ): MediaDurationCoordinator {
        return MediaDurationCoordinator(
            acquirer = acquirer,
            durationRepository = durationRepository,
            parentScope = scope,
            clock = clock,
            maxConcurrentWork = maxConcurrentWork,
            traceRecorder = traceRecorder,
        )
    }

    private fun known(durationMs: Long): MediaDurationState.Known {
        return MediaDurationState.Known(durationMs, MediaDurationProvenance.CONTAINER_PROBE)
    }

    private fun demand(
        identity: String,
        key: MediaDurationKey,
        priority: DurationDemandPriority,
    ): DurationDemand {
        return DurationDemand(
            identity = identity,
            key = key,
            priority = priority,
        )
    }

    private fun key(post: Post): MediaDurationKey {
        return MediaDurationKey(post.id, "fingerprint-${post.id.sourcePostId}")
    }

    private fun post(id: String): Post {
        val media = ImageRef(
            url = "https://example.test/$id.mp4",
            localPath = null,
            mime = "video/mp4",
        )
        return Post(
            id = PostId(SourceKey.HITOMI, id),
            preview = media,
            full = media,
            media = listOf(media),
            pageUrl = null,
            width = 100,
            height = 100,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
        )
    }

    private class RecordingTraceRecorder : MediaDurationTraceRecorder {
        var workloadStarts = 0
        var workloadFinishes = 0
        var publications = 0
        var settled = 0

        override fun record(event: DurationTraceEvent) {
            when (event) {
                is DurationTraceEvent.WorkloadStarted -> workloadStarts += 1
                is DurationTraceEvent.WorkloadFinished -> workloadFinishes += 1
                DurationTraceEvent.Publication -> publications += 1
                DurationTraceEvent.Settled -> settled += 1
                else -> Unit
            }
        }
    }
}
