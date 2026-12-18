package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.gif
import com.theoriacodex.app.viewer.ViewerOwnerTestData.image
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.queue
import com.theoriacodex.app.viewer.ViewerOwnerTestData.request
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.ViewerOwnerTestData.video
import com.theoriacodex.app.media.admission.MEDIA_ADMISSION_STEP_LEASE_MS
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.admission.MEDIA_ADMISSION_TURNS
import com.theoriacodex.app.viewer.state.ViewerPageShape
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaError
import com.theoriacodex.app.viewer.state.ViewerMediaState
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchRequest
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerViewModelPrefetchTest {
    @Test
    fun `a decoded prefetch records the page shape only when asked to (ADR 0342)`() = runTest {
        val shape = ViewerPageShape(2f, moves = false)
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, _, _, _, _ ->
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, decoded = true, shape = shape)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("shapes", listOf(post("gallery", media = (0..2).map { image("$it.jpg") }))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { media -> media.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))

        owner.onAction(
            ViewerAction.QueuePrefetch(
                listOf(
                    ViewerPrefetchRequest(keys[1], distance = 1, decode = true, recordShape = true),
                    ViewerPrefetchRequest(keys[2], distance = 1, decode = true),
                ),
            ),
        )
        runCurrent()

        assertEquals(listOf(null, shape, null), owner.state.value.currentPage?.media.orEmpty().map { media -> media.shape })
    }

    @Test
    fun `neighbors wait for the first media on screen, or until the wait runs out`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                started += media.key
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("prefetch-gate", listOf(post("gallery", media = (0..3).map { image("$it.jpg") }))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { media -> media.key }

        owner.onAction(queue(keys[1]))
        runCurrent()
        assertTrue(started.isEmpty())
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        runCurrent()
        assertEquals(listOf(keys[1]), started)
        owner.onAction(ViewerAction.SelectMedia(2))
        owner.onAction(queue(keys[3]))
        runCurrent()
        assertEquals(listOf(keys[1], keys[3]), started)

        owner.replaceSession(session("prefetch-gate-slow", listOf(post("slow", media = (0..1).map { image("slow-$it.jpg") }))))
        val slow = owner.state.value.currentPage?.media.orEmpty().last().key
        owner.onAction(queue(slow))
        advanceTimeBy(VIEWER_PREFETCH_READY_WAIT_MS - 1)
        runCurrent()
        assertTrue(slow !in started)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(slow, started.last())
    }

    @Test
    fun `a neighbor GIF waits until the current media shows or fails, while other neighbors start at once (ADR 0226)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                started += media.key
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        val media = listOf(image("0.jpg"), image("1.jpg"), gif("2.gif"), image("3.jpg"), gif("4.gif"))
        owner.replaceSession(session("gif-hold", listOf(post("gallery", media = media))))
        val session = requireNotNull(owner.state.value.session)
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(ViewerAction.SelectMedia(1))

        owner.onAction(queue(keys[2], keys[3]))
        runCurrent()
        assertEquals(listOf(keys[3]), started)
        owner.onAction(ViewerAction.MediaReady(session, keys[1], 0L))
        runCurrent()
        assertEquals(listOf(keys[3], keys[2]), started)

        owner.onAction(ViewerAction.SelectMedia(3))
        owner.onAction(queue(keys[4]))
        runCurrent()
        assertEquals(listOf(keys[3], keys[2]), started)
        owner.onAction(ViewerAction.MediaFailed(session, ViewerMediaError.Recoverable(keys[3], "failed")))
        runCurrent()
        assertEquals(listOf(keys[3], keys[2], keys[4]), started)
    }

    @Test
    fun `a neighbor GIF already downloading keeps going when its page becomes current (ADR 0226)`() = runTest {
        val finish = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                if (media.kind == com.theoriacodex.app.viewer.state.ViewerMediaKind.GIF) {
                    try { finish.await() } catch (stop: CancellationException) { cancelled.complete(Unit); throw stop }
                }
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("gif-current", listOf(post("gallery", media = listOf(image("0.jpg"), gif("1.gif"), image("2.jpg"))))))
        val session = requireNotNull(owner.state.value.session)
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(queue(keys[1], keys[2]))
        runCurrent()

        owner.onAction(ViewerAction.SelectMedia(1))
        owner.onAction(queue(keys[2], keys[0]))
        runCurrent()

        assertFalse(cancelled.isCompleted)
        finish.complete(Unit)
        runCurrent()
        assertFalse(cancelled.isCompleted)
    }

    @Test
    fun `a neighbor GIF stops waiting once the hold limit passes, and its hold stays open while that page stays current, even if it never settles (ADR 0226)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, hold ->
                hold()
                started += media.key
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("gif-limit", listOf(post("gallery", media = listOf(image("0.jpg"), gif("1.gif"))))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }

        owner.onAction(queue(keys[1]))
        advanceTimeBy(VIEWER_GIF_HOLD_MAX_MS - 1)
        assertEquals(emptyList<Any>(), started)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(keys[1]), started)
    }

    @Test
    fun `the hold limit runs per visit of the current page, so a page reached just before it passes and a page visited again each wait their own (ADR 0226)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, hold ->
                hold()
                started += media.key
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        val media = listOf(image("0.jpg"), image("1.jpg"), gif("2.gif"), gif("3.gif"))
        owner.replaceSession(session("gif-visits", listOf(post("gallery", media = media))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }

        owner.onAction(queue(keys[2]))
        advanceTimeBy(VIEWER_GIF_HOLD_MAX_MS - 1)
        owner.onAction(ViewerAction.SelectMedia(1))
        owner.onAction(queue(keys[2]))
        advanceTimeBy(2)
        runCurrent()
        assertEquals(emptyList<Any>(), started)
        advanceTimeBy(VIEWER_GIF_HOLD_MAX_MS)
        runCurrent()
        assertEquals(listOf(keys[2]), started)

        owner.onAction(ViewerAction.SelectMedia(0))
        owner.onAction(ViewerAction.SelectMedia(1))
        owner.onAction(queue(keys[3]))
        advanceTimeBy(VIEWER_GIF_HOLD_MAX_MS - 1)
        runCurrent()
        assertEquals(listOf(keys[2]), started)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(keys[2], keys[3]), started)
    }

    @Test
    fun `a downloading neighbour GIF's next turn waits while a newly opened page loads, and goes on once it settles (ADR 0226)`() = runTest {
        val chunk = CompletableDeferred<Unit>()
        val resumed = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, hold ->
                if (media.kind == com.theoriacodex.app.viewer.state.ViewerMediaKind.GIF) {
                    chunk.await()
                    hold()
                    resumed += media.key
                }
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("gif-chunk", listOf(post("gallery", media = listOf(image("0.jpg"), gif("1.gif"), image("2.jpg"))))))
        val session = requireNotNull(owner.state.value.session)
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(queue(keys[1]))
        runCurrent()

        owner.onAction(ViewerAction.SelectMedia(2))
        owner.onAction(queue(keys[1]))
        chunk.complete(Unit)
        runCurrent()
        assertEquals(emptyList<Any>(), resumed)
        owner.onAction(ViewerAction.MediaReady(session, keys[2], 0L))
        runCurrent()
        assertEquals(listOf(keys[1]), resumed)
    }

    @Test
    fun `a downloading neighbour's hold that restarts partway through a visit waits only what is left of that visit's limit (ADR 0226)`() = runTest {
        val chunk = CompletableDeferred<Unit>()
        val resumed = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, hold ->
                if (media.kind == com.theoriacodex.app.viewer.state.ViewerMediaKind.GIF) {
                    chunk.await()
                    withTimeoutOrNull(VIEWER_GIF_HOLD_MAX_MS - 1) { hold() }
                    hold()
                    resumed += media.key
                }
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("gif-restart", listOf(post("gallery", media = listOf(image("0.jpg"), gif("1.gif"), image("2.jpg"))))))
        val session = requireNotNull(owner.state.value.session)
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(queue(keys[1]))
        runCurrent()

        owner.onAction(ViewerAction.SelectMedia(2))
        owner.onAction(queue(keys[1]))
        chunk.complete(Unit)
        advanceTimeBy(VIEWER_GIF_HOLD_MAX_MS - 1)
        runCurrent()
        assertEquals(emptyList<Any>(), resumed)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(keys[1]), resumed)
    }

    @Test
    fun `decoding a downloaded image does not wait for a download slot, and happens once`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, request, _, _ ->
                started += media.key
                if (media.key.mediaIndex == 3) ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, decoded = request.distance <= 1) else awaitCancellation()
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("decode-slot", listOf(post("gallery", media = (0..3).map { image("$it.jpg") }))))
        val session = requireNotNull(owner.state.value.session)
        val keys = owner.state.value.currentPage?.media.orEmpty().map { media -> media.key }
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(queue(keys[3], distance = 3))
        runCurrent()
        owner.onAction(queue(keys[3], distance = 3))
        runCurrent()
        assertEquals(listOf(keys[3]), started)

        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1]), request(keys[2]))))
        runCurrent()
        val close = ViewerPrefetchRequest(keys[3], distance = 1, decode = true)
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1]), request(keys[2]), close)))
        runCurrent()
        assertEquals(listOf(keys[3], keys[1], keys[2], keys[3]), started)

        owner.onAction(ViewerAction.QueuePrefetch(listOf(close)))
        runCurrent()
        assertEquals(4, started.size)
        owner.onAction(ViewerAction.QueuePrefetch(emptyList()))
        runCurrent()
    }

    @Test
    fun `prefetch skips unknown, repeated and settled media and forgets what a resolution replaced`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                started += media.key
                ViewerPrefetchResult(if (media.key.mediaIndex == 1) ViewerPrefetchOutcome.SKIPPED else ViewerPrefetchOutcome.FAILED)
            },
            scopeOverride = this,
        )
        val gallery = post("gallery", media = (0..2).map { image("$it.jpg") })
        owner.replaceSession(session("ledger", listOf(gallery)))
        val session = requireNotNull(owner.state.value.session)
        val (k0, k1, k2) = owner.state.value.currentPage?.media.orEmpty().map { media -> media.key }
        owner.onAction(ViewerAction.MediaReady(session, k0, 0L))
        val unknownPost = com.theoriacodex.app.viewer.state.ViewerMediaKey(PostId(SourceKey.PIXIV, "gone"), 0)
        val unknownIndex = com.theoriacodex.app.viewer.state.ViewerMediaKey(gallery.id, 7)

        owner.onAction(queue(k1, unknownPost, k1, k2, unknownIndex))
        advanceUntilIdle()
        assertEquals(listOf(k1, k2), started)
        owner.onAction(queue(k1, k2))
        advanceUntilIdle()
        assertEquals(listOf(k1, k2), started)

        owner.applyResolvedPost(gallery.copy(title = "Resolved"))
        owner.onAction(queue(k1))
        advanceUntilIdle()
        assertEquals(listOf(k1, k2, k1), started)
    }

    @Test
    fun `a changed stream selection re-keys the neighbor's prefetch, stopping the old server's pending warm-up and running the new one once (ADR 0229)`() = runTest {
        val started = mutableListOf<String?>()
        val cancelled = mutableListOf<String?>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, _, request, _, _ ->
                started += request.streamLabel
                if (request.streamLabel == "A") {
                    try { awaitCancellation() } finally { cancelled += request.streamLabel }
                }
                ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
            },
            scopeOverride = this,
        )
        owner.replaceSession(session("rekey", listOf(post("playing"), post("next", media = listOf(video("next.mp4"))))))
        val session = requireNotNull(owner.state.value.session)
        owner.onAction(ViewerAction.MediaReady(session, requireNotNull(owner.state.value.currentMedia).key, 0L))
        val next = owner.state.value.pages[1].media.single().key
        fun queueOn(label: String) = ViewerAction.QueuePrefetch(listOf(request(next, distance = 1).copy(streamLabel = label)))

        owner.onAction(queueOn("A"))
        runCurrent()
        owner.onAction(queueOn("B"))
        advanceUntilIdle()
        owner.onAction(queueOn("B"))
        advanceUntilIdle()

        assertEquals(listOf("A", "B"), started)
        assertEquals(listOf("A"), cancelled)
    }

    @Test
    fun `prefetch limits active work and cancels neighbors that are no longer desired`() = runTest {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val startedKeys = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val cancelledKeys = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                val current = active.incrementAndGet()
                peak.updateAndGet { previous -> maxOf(previous, current) }
                synchronized(startedKeys) { startedKeys += media.key }
                try {
                    awaitCancellation()
                } finally {
                    active.decrementAndGet()
                    synchronized(cancelledKeys) { cancelledKeys += media.key }
                }
            },
            scopeOverride = this,
        )
        owner.replaceSession(
            session(
                "prefetch-window",
                listOf(post("gallery", media = (0..5).map { index -> image("$index.jpg") })),
            ),
        )
        val keys = owner.state.value.currentPage?.media.orEmpty().map { media -> media.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys.first(), 0L))

        owner.onAction(queue(*keys.toTypedArray()))
        runCurrent()

        assertEquals(MEDIA_ADMISSION_TURNS, active.get())
        assertEquals(MEDIA_ADMISSION_TURNS, peak.get())
        assertEquals(keys.take(2).toSet(), synchronized(startedKeys) { startedKeys.toSet() })

        val replacementNeighbor = keys.last()
        owner.onAction(queue(replacementNeighbor))
        runCurrent()

        assertEquals(1, active.get())
        assertEquals(replacementNeighbor, synchronized(startedKeys) { startedKeys.last() })
        assertTrue(keys.take(2).all { key -> key in synchronized(cancelledKeys) { cancelledKeys.toSet() } })

        owner.onAction(ViewerAction.QueuePrefetch(emptyList()))
        runCurrent()
        assertEquals(0, active.get())
    }

    @Test
    fun `two slow neighbour GIF downloads delay a video and an image prefetch by at most one step lease (ADR 0234)`() = runTest {
        val startedAt = mutableMapOf<com.theoriacodex.app.viewer.state.ViewerMediaKey, Long>()
        val admission = MediaAdmission()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = spoolLikePrefetcher(admission) { media ->
                startedAt[media.key] = currentTime
                if (media.kind == com.theoriacodex.app.viewer.state.ViewerMediaKind.GIF) awaitCancellation()
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = backgroundScope,
            admission = admission,
        )
        val media = listOf(image("0.jpg"), gif("1.gif"), gif("2.gif"), video("3.mp4"), image("4.jpg"))
        owner.replaceSession(session("slow-gifs", listOf(post("gallery", media = media))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]))))
        runCurrent()
        val gifsStarted = currentTime

        owner.onAction(ViewerAction.QueuePrefetch(listOf(1, 2, 1, 1).mapIndexed { index, distance -> request(keys[index + 1], distance) }))
        advanceTimeBy(MEDIA_ADMISSION_STEP_LEASE_MS + 1)

        assertEquals(setOf(gifsStarted), keys.drop(1).take(2).map(startedAt::getValue).toSet())
        assertEquals(gifsStarted + MEDIA_ADMISSION_STEP_LEASE_MS, startedAt[keys[3]])
        assertEquals(gifsStarted + MEDIA_ADMISSION_STEP_LEASE_MS, startedAt[keys[4]])
    }

    @Test
    fun `a neighbour GIF download whose page opens keeps going and gives its prefetch turn to the next neighbour at once (ADR 0234)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val cancelled = CompletableDeferred<Unit>()
        val admission = MediaAdmission()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = spoolLikePrefetcher(admission) { media ->
                started += media.key
                if (media.kind == com.theoriacodex.app.viewer.state.ViewerMediaKind.GIF) {
                    try { awaitCancellation() } catch (stop: CancellationException) { cancelled.complete(Unit); throw stop }
                }
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = backgroundScope,
            admission = admission,
        )
        val media = listOf(image("0.jpg"), gif("1.gif"), gif("2.gif"), image("3.jpg"))
        owner.replaceSession(session("gif-opens", listOf(post("gallery", media = media))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]))))
        runCurrent()
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]), request(keys[3]))))
        runCurrent()
        assertEquals(listOf(keys[1], keys[2]), started)

        owner.onAction(ViewerAction.SelectMedia(1))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[2], distance = 1), request(keys[3]))))
        runCurrent()

        assertEquals(listOf(keys[1], keys[2], keys[3]), started)
        assertFalse(cancelled.isCompleted)
    }

    @Test
    fun `a swipe re-ranks every waiting neighbour before the turn the opened GIF frees is granted (ADR 0234)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val admission = MediaAdmission()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = spoolLikePrefetcher(admission) { media ->
                started += media.key
                awaitCancellation()
            },
            scopeOverride = backgroundScope,
            admission = admission,
        )
        val media = listOf(image("0.jpg"), gif("1.gif"), image("2.jpg"), image("3.jpg"), image("4.jpg"))
        owner.replaceSession(session("swipe-rerank", listOf(post("gallery", media = media))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[4], distance = 4))))
        runCurrent()
        owner.onAction(
            ViewerAction.QueuePrefetch(
                listOf(request(keys[1], distance = 1), request(keys[4], distance = 4), request(keys[3], distance = 3), request(keys[2])),
            ),
        )
        runCurrent()
        assertEquals(listOf(keys[1], keys[4]), started)

        owner.onAction(ViewerAction.SelectMedia(1))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[2], distance = 1), request(keys[3]), request(keys[4], distance = 3))))
        runCurrent()

        assertEquals(listOf(keys[1], keys[4], keys[2]), started)
    }

    @Test
    fun `both next-swipe neighbours from the planner start before farther ones, a GIF among them (ADR 0234)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val admission = MediaAdmission()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = spoolLikePrefetcher(admission) { media ->
                started += media.key
                awaitCancellation()
            },
            scopeOverride = backgroundScope,
            admission = admission,
        )
        val media = (0..6).map { index -> if (index == 4) gif("$index.gif") else image("$index.jpg") }
        owner.replaceSession(session("planner-order", listOf(post("gallery", media = media))))
        owner.onAction(ViewerAction.SelectMedia(3))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[3], 0L))

        owner.onAction(viewerPrefetchAction(owner.state.value.pages, current = keys[3], swipeTarget = null))
        runCurrent()

        assertEquals(setOf(keys[4], keys[2]), started.toSet())
    }

    @Test
    fun `a swipe that cancels a neighbour hands its turn to the new next-swipe neighbour, even when cancellation resumes at once (ADR 0234)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                started += media.key
                awaitCancellation()
            },
            scopeOverride = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )
        owner.replaceSession(session("swipe-cancel", listOf(post("gallery", media = (0..5).map { index -> image("$index.jpg") }))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]))))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]), request(keys[5], distance = 5), request(keys[3], distance = 3))))
        assertEquals(listOf(keys[1], keys[2]), started)

        owner.onAction(ViewerAction.SelectMedia(2))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[3], distance = 1), request(keys[5], distance = 3))))

        assertEquals(listOf(keys[1], keys[2], keys[3]), started)
    }

    @Test
    fun `opening a downloading GIF gives its turn to a newly wanted next-swipe neighbour before an older distant waiter, even when the swipe runs inside a coroutine (ADR 0234)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val immediate = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val admission = MediaAdmission()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = spoolLikePrefetcher(admission) { media ->
                started += media.key
                awaitCancellation()
            },
            scopeOverride = immediate,
            admission = admission,
        )
        val media = listOf(image("0.jpg"), gif("1.gif"), image("2.jpg"), image("3.jpg"), image("4.jpg"))
        owner.replaceSession(session("fresh-contender", listOf(post("gallery", media = media))))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        val session = requireNotNull(owner.state.value.session)
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]))))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]), request(keys[3], distance = 3))))
        runCurrent()
        assertEquals(setOf(keys[1], keys[2]), started.toSet())

        immediate.launch {
            owner.onAction(ViewerAction.SelectMedia(1))
            owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[0], distance = 1), request(keys[2], distance = 1), request(keys[3]))))
        }
        runCurrent()

        assertEquals(keys[0], started.last())
        assertFalse(keys[3] in started)
    }

    @Test
    fun `a resolution that replaces a post cancels its prefetches without handing a freed turn to another of them (ADR 0234)`() = runTest {
        val started = mutableListOf<com.theoriacodex.app.viewer.state.ViewerMediaKey>()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                started += media.key
                awaitCancellation()
            },
            scopeOverride = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
        )
        val gallery = post("gallery", media = (0..3).map { index -> image("$index.jpg") })
        owner.replaceSession(session("resolution-batch", listOf(gallery)))
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), keys[0], 0L))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]))))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1), request(keys[2]), request(keys[3], distance = 3))))
        assertEquals(listOf(keys[1], keys[2]), started)

        owner.applyResolvedPost(gallery)

        assertEquals(listOf(keys[1], keys[2]), started)
    }

    @Test
    fun `a cancelled GIF download still unwinding does not keep a newer queued prefetch of it alive when its page opens (ADR 0234)`() = runTest {
        val gifStarts = AtomicInteger()
        val owner = testViewerOwner(
            savedStateHandle = SavedStateHandle(),
            mediaPrefetcher = ViewerMediaPrefetcher { _, media, _, _, _ ->
                if (media.kind == com.theoriacodex.app.viewer.state.ViewerMediaKind.GIF) {
                    gifStarts.incrementAndGet()
                    try { awaitCancellation() } finally { withContext(NonCancellable) { delay(60_000) } }
                }
                ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED)
            },
            scopeOverride = backgroundScope,
        )
        val media = listOf(image("0.jpg"), gif("1.gif"), image("2.jpg"), image("3.jpg"))
        owner.replaceSession(session("stale-gif", listOf(post("gallery", media = media))))
        val session = requireNotNull(owner.state.value.session)
        val keys = owner.state.value.currentPage?.media.orEmpty().map { item -> item.key }
        owner.onAction(ViewerAction.MediaReady(session, keys[0], 0L))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[1], distance = 1))))
        runCurrent()
        assertEquals(1, gifStarts.get())

        owner.onAction(ViewerAction.SelectMedia(3))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[2], distance = 1))))
        runCurrent()
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[2], distance = 1), request(keys[1]))))
        runCurrent()
        owner.onAction(ViewerAction.SelectMedia(1))
        owner.onAction(ViewerAction.QueuePrefetch(listOf(request(keys[0], distance = 1), request(keys[2], distance = 1))))
        owner.onAction(ViewerAction.MediaReady(session, keys[1], 0L))
        runCurrent()

        assertEquals(1, gifStarts.get())
    }

    private fun spoolLikePrefetcher(admission: MediaAdmission, prefetch: suspend (ViewerMediaState) -> ViewerPrefetchResult) =
        ViewerMediaPrefetcher { _, media, _, role, hold ->
            if (media.kind != com.theoriacodex.app.viewer.state.ViewerMediaKind.GIF) return@ViewerMediaPrefetcher prefetch(media)
            val transfer = admission.transfer()
            val consumer = transfer.join(role.value)
            val reservation = if (role.value.onScreen) null else transfer.reserve(currentCoroutineContext()[Job])
            coroutineScope {
                val follow = launch { role.collect { consumer.role = it } }
                try {
                    yield()
                    if (!role.value.onScreen) hold()
                    transfer.withTurn(reservation) { prefetch(media) }
                } finally {
                    follow.cancel()
                    consumer.close()
                }
            }
        }
}
