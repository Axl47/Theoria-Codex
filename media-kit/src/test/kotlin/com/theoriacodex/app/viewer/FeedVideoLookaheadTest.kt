package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedVideoLookaheadTest {
    @Test fun `cards start only once the window holds still, so a fling past them prefetches nothing (ADR 0262)`() = runTest {
        val feed = FakeFeed(this)
        feed.lookahead.update(FEED, clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS - 50)
        feed.lookahead.update(FEED, clips(3, 4))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS - 50)
        feed.lookahead.update(FEED, clips(5, 6))
        runCurrent()
        assertEquals(emptyList<String>(), feed.started)

        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_5"), feed.started)
    }

    @Test fun `cards fetch one at a time, nearest first, and a card that comes on screen hands over at once (ADR 0262)`() = runTest {
        val feed = FakeFeed(this)
        feed.lookahead.update(FEED, clips(1, 2, 3))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1"), feed.started)

        feed.lookahead.update(FEED, clips(2, 3, 4))
        runCurrent()

        assertEquals(listOf("clip_1"), feed.cancelled)
        assertEquals(listOf("clip_1", "clip_2"), feed.started)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.finish("clip_2")
        feed.finish("clip_3")
        assertEquals(listOf("clip_1", "clip_2", "clip_3", "clip_4"), feed.started)
        feed.lookahead.update(FEED, clips(3, 4))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(4, feed.started.size)
    }

    @Test fun `playback takes a card's prefetch over, cancelling it at once so the next card goes ahead (ADR 0262)`() = runTest {
        val feed = FakeFeed(this)
        feed.lookahead.update(FEED, clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        val handedOver = feed.lookahead.handOver(clips(1).single())
        runCurrent()

        assertEquals(true, handedOver?.isCompleted)
        assertEquals(listOf("clip_1"), feed.cancelled)
        assertEquals(listOf("clip_1", "clip_2"), feed.started)
        assertNull(feed.lookahead.handOver(clips(3).single()))
    }

    @Test fun `a feed prefetch waits behind the Viewer's next swipe for a turn (ADR 0262)`() = runTest {
        val admission = MediaAdmission(turns = 1)
        val feed = FakeFeed(this, admission)
        val viewerHeld = CompletableDeferred<Unit>()
        viewerStep(admission, feed, "viewer-held", viewerHeld)
        runCurrent()
        feed.lookahead.update(FEED, clips(1))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        viewerStep(admission, feed, "viewer-next", null)
        runCurrent()

        viewerHeld.complete(Unit)
        runCurrent()

        assertEquals(listOf("viewer-held", "viewer-next", "clip_1"), feed.started)
    }

    @Test fun `the feed holds at most one turn, so a next swipe that arrives while its fetch stalls still starts at once (ADR 0262)`() = runTest {
        val admission = MediaAdmission(turns = 2)
        val feed = FakeFeed(this, admission)
        feed.lookahead.update(FEED, clips(1, 2, 3))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        viewerStep(admission, feed, "viewer-next", null)
        runCurrent()

        assertEquals(listOf("clip_1", "viewer-next"), feed.started)
    }

    @Test fun `metered networks prefetch nothing, also for a card whose turn comes after the switch (ADR 0262)`() = runTest {
        val feed = FakeFeed(this)
        feed.lookahead.update(FEED, clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.metered = true
        feed.finish("clip_1")
        assertEquals(listOf("clip_1"), feed.started)

        feed.lookahead.update(FEED, clips(3))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_1"), feed.started)
    }

    @Test fun `streams the cache cannot hold get a warm-up and local files nothing (ADR 0262)`() = runTest {
        val feed = FakeFeed(this)
        val manifest = VideoPlaybackRequest("https://cdn.example/index.m3u8", HEADERS)
        val local = VideoPlaybackRequest("/storage/emulated/0/clip.mp4", HEADERS)
        feed.lookahead.update(FEED, listOf(manifest, local) + clips(2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("index.m3u8"), feed.warmed)
        assertEquals(listOf("clip_2"), feed.started)
    }

    @Test fun `the latest feed owns the window, and one that leaves gives it back to the feed before it (ADR 0262)`() = runTest {
        val feed = FakeFeed(this)
        val second = Any()
        val third = Any()
        feed.lookahead.update(FEED, clips(1))
        feed.lookahead.update(second, clips(2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        feed.lookahead.stop(FEED)
        runCurrent()
        assertEquals(listOf("clip_2"), feed.started)
        assertEquals(emptyList<String>(), feed.cancelled)

        feed.lookahead.update(third, clips(3))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.lookahead.stop(third)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_2", "clip_3"), feed.cancelled)
        assertEquals(listOf("clip_2", "clip_3", "clip_2"), feed.started)
    }

    @Test fun `stopping cancels the running prefetch and every queued or pending card (ADR 0262)`() = runTest {
        val feed = FakeFeed(this)
        feed.lookahead.update(FEED, clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.lookahead.update(FEED, clips(1, 2, 3))

        feed.lookahead.stop()
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_1"), feed.cancelled)
        assertEquals(listOf("clip_1"), feed.started)
    }

    private fun TestScope.viewerStep(admission: MediaAdmission, feed: FakeFeed, name: String, gate: CompletableDeferred<Unit>?) = backgroundScope.launch {
        val transfer = admission.transfer()
        transfer.join(AdmissionRole.NEXT_SWIPE)
        transfer.withTurn {
            feed.started += name
            gate?.await()
        }
    }

    private class FakeFeed(private val test: TestScope, admission: MediaAdmission = MediaAdmission()) {
        val started = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val warmed = mutableListOf<String>()
        var metered = false
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val lookahead = FeedVideoLookahead(
            scope = test.backgroundScope,
            admission = admission,
            metered = { metered },
            prefetch = { request ->
                val name = request.name
                started += name
                try {
                    gates.getOrPut(name) { CompletableDeferred() }.await()
                } catch (error: CancellationException) {
                    cancelled += name
                    throw error
                }
            },
            warm = { request -> warmed += request.name },
        )

        fun finish(name: String) {
            gates.getValue(name).complete(Unit)
            test.runCurrent()
        }
    }
}

private val FEED = Any()

private val HEADERS = mapOf("Referer" to "https://example.test/")

private fun clips(vararg numbers: Int) = numbers.map { VideoPlaybackRequest("https://cdn.example/clip_$it.mp4", HEADERS) }

private val VideoPlaybackRequest.name: String get() = location.substringAfterLast('/').removeSuffix(".mp4")
