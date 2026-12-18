package com.theoriacodex.app.viewer

import android.app.Application
import com.theoriacodex.app.media.admission.AdmissionRole
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.search.FEED_PLAYER_ACTIVATION_DELAY_MS
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FeedVideoLookaheadTest {
    @Test fun `cards start only once the window holds still, so a fling past them prefetches nothing (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS - 50)
        feed.grid.adjacent(clips(3, 4))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS - 50)
        feed.grid.adjacent(clips(5, 6))
        runCurrent()
        assertEquals(emptyList<String>(), feed.started)

        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_5"), feed.started)
        assertTrue(FEED_VIDEO_LOOKAHEAD_SETTLE_MS > FEED_PLAYER_ACTIVATION_DELAY_MS)
    }

    @Test fun `cards fetch one at a time, nearest first, and a new window starts over from its first unfetched card (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1, 2, 3))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1"), feed.started)

        feed.grid.adjacent(clips(2, 3, 4))
        runCurrent()
        assertEquals(listOf("clip_1"), feed.cancelled)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.finish("clip_2")
        feed.finish("clip_3")
        assertEquals(listOf("clip_1", "clip_2", "clip_3", "clip_4"), feed.started)

        feed.grid.adjacent(clips(3, 4))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "clip_2", "clip_3", "clip_4", "clip_4"), feed.started)
    }

    @Test fun `cards start only while every feed player is idle, and one that loads or stalls cancels the fetch until all are idle again (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.idle.value = false
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 4)
        assertEquals(emptyList<String>(), feed.started)

        feed.idle.value = true
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1"), feed.started)

        feed.idle.value = false
        runCurrent()
        assertEquals(listOf("clip_1"), feed.cancelled)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 4)
        assertEquals(listOf("clip_1"), feed.started)

        feed.idle.value = true
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "clip_1"), feed.started)
    }

    @Test fun `while players are busy each card of the next row is warmed once and nothing is downloaded (ADR 0311)`() = runTest {
        val feed = FakeFeed(this)
        feed.idle.value = false
        feed.grid.adjacent(clips(1, 2, 3, 4))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS - 1)
        assertTrue(feed.warmed.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf("clip_1", "clip_2"), feed.warmed)
        assertTrue(feed.started.isEmpty())

        feed.idle.value = true
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.idle.value = false
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "clip_2"), feed.warmed)

        feed.grid.adjacent(clips(3, 4, 5, 6))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "clip_2", "clip_3", "clip_4"), feed.warmed)
    }

    @Test fun `a stream warmed while players were idle is not warmed again when they turn busy (ADR 0311)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(listOf(MANIFEST))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.idle.value = false
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("index.m3u8"), feed.warmed)
    }

    @Test fun `only a download replaces a next-row warm-up, and a stream that scrolls on keeps it (ADR 0311)`() = runTest {
        val feed = FakeFeed(this, holdWarmUps = true)
        feed.idle.value = false
        feed.grid.adjacent(listOf(MANIFEST))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        checkNotNull(feed.transfers.press()).invoke(MANIFEST)
        feed.grid.visible(listOf(MANIFEST))
        feed.grid.adjacent(emptyList())
        runCurrent()
        assertEquals(listOf("index.m3u8"), feed.warmed)
        assertEquals(listOf("index.m3u8"), feed.running)

        feed.release("index.m3u8")
        feed.grid.visible(emptyList())
        feed.grid.adjacent(clips(1))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        checkNotNull(feed.transfers.press()).invoke(clips(1).single())
        runCurrent()
        assertEquals(listOf("index.m3u8", "clip_1"), feed.warmed)
        assertTrue(feed.started.isEmpty())

        feed.grid.visible(clips(1))
        runCurrent()
        assertEquals(listOf("clip_1"), feed.started)
        assertEquals(listOf("clip_1"), feed.running)
    }

    @Test fun `only the next row is ever warming, however the window shifts (ADR 0311)`() = runTest {
        val feed = FakeFeed(this, holdWarmUps = true)
        feed.idle.value = false
        feed.grid.adjacent(clips(3, 4))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.grid.adjacent(clips(1, 2, 3, 4))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_1", "clip_2"), feed.running)
    }

    @Test fun `a stream whose idle warm-up did not go out is warmed when players turn busy (ADR 0311)`() = runTest {
        val feed = FakeFeed(this)
        val second = VideoPlaybackRequest("https://cdn.example/second.m3u8", HEADERS)
        feed.refusedWhileIdle += "second.m3u8"
        feed.grid.adjacent(listOf(MANIFEST, second))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("index.m3u8"), feed.warmed)

        feed.idle.value = false
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("index.m3u8", "second.m3u8"), feed.warmed)
    }

    @Test fun `a warm-up that did not go out is tried again, and a fling cancels the ones in flight (ADR 0311)`() = runTest {
        val feed = FakeFeed(this, holdWarmUps = true)
        feed.idle.value = false
        feed.metered.value = true
        runCurrent()
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertTrue(feed.warmed.isEmpty())

        feed.metered.value = false
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "clip_2"), feed.running)

        feed.grid.adjacent(emptyList())
        runCurrent()
        assertTrue(feed.running.isEmpty())

        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "clip_2"), feed.running)
    }

    @Test fun `no next-row warm-up starts on a metered network or for a feed that is gone (ADR 0311)`() = runTest {
        val feed = FakeFeed(this)
        feed.idle.value = false
        feed.metered.value = true
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 2)
        feed.metered.value = false
        feed.grid.hide()
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 2)

        assertTrue(feed.warmed.isEmpty())
        assertTrue(feed.started.isEmpty())
    }

    @Test fun `random window, player, network and Viewer changes never leave a transfer running where none may (ADR 0311)`() = runTest {
        repeat(RANDOM_RUNS) { seed ->
            val random = Random(seed)
            val feed = FakeFeed(this, holdWarmUps = true)
            val open = mutableSetOf<String>()
            var covered = false
            var shown = true
            var window = emptyList<String>()
            repeat(RANDOM_STEPS) { step ->
                when (random.nextInt(8)) {
                    0 -> random.nextInt(1, 5).let { first ->
                        val next = clips(*IntArray(random.nextInt(5)) { first + it })
                        window = next.map { it.name }
                        feed.grid.adjacent(next)
                    }
                    1 -> feed.idle.value = !feed.idle.value
                    2 -> feed.metered.value = !feed.metered.value
                    3 -> { covered = !covered; feed.transfers.viewer(route = covered) }
                    4 -> clips(random.nextInt(1, 9)).single().let { clip ->
                        if (open.add(clip.name)) feed.transfers.open(clip.transferKey, atStart = true)
                        else { open.remove(clip.name); feed.transfers.close(clip.transferKey) }
                    }
                    5 -> { shown = !shown; if (shown) feed.grid.show() else feed.grid.hide() }
                    6 -> feed.running.randomOrNull(random)?.let(feed::release)
                    else -> advanceTimeBy(random.nextLong(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 2))
                }
                runCurrent()
                val context = "seed $seed step $step: ${feed.running}"
                if (feed.metered.value || covered || !shown) assertEquals(context, emptyList<String>(), feed.running)
                assertEquals(context, emptyList<String>(), feed.running.filter { it in open })
                assertEquals(context, feed.running.distinct(), feed.running)
                assertTrue(context, feed.running.size <= FEED_VIDEO_WARM_CARDS)
                assertEquals(context, emptyList<String>(), feed.running.filterNot { it in window })
            }
            feed.grid.hide()
            runCurrent()
            assertEquals("seed $seed", emptyList<String>(), feed.running)
            assertEquals("seed $seed", 0, feed.transfers.activeSpeculativeCount())
        }
    }

    @Test fun `a running fetch promoted to visible survives losing its adjacent window`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.grid.visible(clips(1))
        feed.grid.adjacent(emptyList())
        runCurrent()
        assertEquals(listOf("clip_1"), feed.started)
        assertTrue(feed.cancelled.isEmpty())
        feed.finish("clip_1")
    }

    @Test fun `a drain gates the next fetch without restarting the settled window (ADR 0275)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(50)
        feed.transfers.draining(true)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS)
        assertTrue(feed.started.isEmpty())
        feed.transfers.draining(false)
        runCurrent()
        assertEquals(listOf("clip_1"), feed.started)
        feed.transfers.draining(true)
        runCurrent()
        assertTrue(feed.cancelled.isEmpty())
        feed.finish("clip_1")
        assertEquals(listOf("clip_1"), feed.started)
        feed.transfers.draining(false)
        runCurrent()
        assertEquals(listOf("clip_1", "clip_2"), feed.started)
    }

    @Test fun `a metered network cancels the running fetch, and an unmetered one resumes it without a new window (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        feed.metered.value = true
        runCurrent()
        assertEquals(listOf("clip_1"), feed.cancelled)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 4)
        assertEquals(listOf("clip_1"), feed.started)

        feed.metered.value = false
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "clip_1"), feed.started)
    }

    @Test fun `a card cancelled while its window leaves and comes back is fetched again, not counted done (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        feed.grid.adjacent(clips(3))
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_1"), feed.cancelled)
        assertEquals(listOf("clip_1", "clip_1"), feed.started)
    }

    @Test fun `a card whose movie box another writer still held is fetched again on the window's next pass (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.tailHeldElsewhere += "clip_1"
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.finish("clip_1")
        feed.finish("clip_2")
        assertEquals(listOf("clip_1", "clip_2"), feed.started)

        feed.tailHeldElsewhere.clear()
        feed.idle.value = false
        runCurrent()
        feed.idle.value = true
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.finish("clip_1")

        assertEquals(listOf("clip_1", "clip_2", "clip_1"), feed.started)
    }

    @Test fun `a next swipe pauses the feed's fetch and the feed waits until it is done (ADR 0263)`() = runTest {
        val admission = MediaAdmission(turns = 2)
        val feed = FakeFeed(this, admission)
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        val swipe = CompletableDeferred<Unit>()
        viewerStep(admission, feed, "viewer-next", swipe)
        runCurrent()
        assertEquals(listOf("clip_1"), feed.cancelled)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS * 4)
        assertEquals(listOf("clip_1", "viewer-next"), feed.started)

        swipe.complete(Unit)
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        assertEquals(listOf("clip_1", "viewer-next", "clip_1"), feed.started)
    }

    @Test fun `playback takes a running card over by cache key, and the next card goes ahead at once (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        val key = clips(1).single().transferKey
        feed.transfers.open(key, atStart = true)
        runCurrent()
        assertEquals(listOf("clip_1"), feed.cancelled)
        assertEquals(listOf("clip_1", "clip_2"), feed.started)
        feed.transfers.close(key)
    }

    @Test fun `streams the cache cannot hold get a warm-up and local files nothing (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        val local = VideoPlaybackRequest("/storage/emulated/0/clip.mp4", HEADERS)
        feed.grid.adjacent(listOf(MANIFEST, local) + clips(2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("index.m3u8"), feed.warmed)
        assertEquals(listOf("clip_2"), feed.started)
    }

    @Test fun `the latest feed owns the window, and one that leaves gives it back to the feed before it (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        val second = FeedVideoWindow(feed.transfers)
        val third = FeedVideoWindow(feed.transfers)
        feed.grid.adjacent(clips(1))
        second.adjacent(clips(2))
        second.show()
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        feed.grid.hide()
        runCurrent()
        assertEquals(listOf("clip_2"), feed.started)
        assertEquals(emptyList<String>(), feed.cancelled)

        third.adjacent(clips(3))
        third.show()
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        third.hide()
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)

        assertEquals(listOf("clip_2", "clip_3"), feed.cancelled)
        assertEquals(listOf("clip_2", "clip_3", "clip_2"), feed.started)
    }

    @Test fun `stopping cancels the running prefetch and every pending card (ADR 0263)`() = runTest {
        val feed = FakeFeed(this)
        feed.grid.adjacent(clips(1, 2))
        advanceTimeBy(FEED_VIDEO_LOOKAHEAD_SETTLE_MS + 1)
        feed.grid.adjacent(clips(1, 2, 3))

        feed.grid.hide()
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

    private class FakeFeed(
        private val test: TestScope,
        admission: MediaAdmission = MediaAdmission(),
        holdWarmUps: Boolean = false,
    ) {
        val running = mutableListOf<String>()
        val started = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        val warmed = mutableListOf<String>()
        val refusedWhileIdle = mutableSetOf<String>()
        val tailHeldElsewhere = mutableSetOf<String>()
        val idle = MutableStateFlow(true)
        val metered = MutableStateFlow(false)
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
        val transfers = VideoTransfers(test.backgroundScope, { !metered.value }, metered) { work ->
            val name = work.request.name
            if (metered.value || work.reason == VideoDemand.LOOKAHEAD && name in refusedWhileIdle) {
                return@VideoTransfers ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
            }
            if (work.request.usesSharedCache() && work.reason != VideoDemand.NEXT_ROW_WARM) {
                started += name
                running += name
                try {
                    gates.getOrPut(name) { CompletableDeferred() }.await()
                } catch (error: CancellationException) {
                    cancelled += name
                    throw error
                } finally {
                    running -= name
                }
            } else {
                warmed += name
                if (holdWarmUps) {
                    running += name
                    try {
                        gates.getOrPut(name) { CompletableDeferred() }.await()
                    } finally {
                        running -= name
                    }
                }
            }
            ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, complete = name !in tailHeldElsewhere)
        }
        val grid = FeedVideoWindow(transfers).apply { show() }

        init {
            FeedVideoLookahead(transfers, admission, idle)
        }

        fun release(name: String) {
            gates.remove(name)?.complete(Unit)
        }

        fun finish(name: String) {
            gates.getValue(name).complete(Unit)
            test.runCurrent()
        }
    }
}

private const val RANDOM_RUNS = 150
private const val RANDOM_STEPS = 60
private val HEADERS = mapOf("Referer" to "https://example.test/")
private val MANIFEST = VideoPlaybackRequest("https://cdn.example/index.m3u8", HEADERS)

private fun clips(vararg numbers: Int) = numbers.map { VideoPlaybackRequest("https://cdn.example/clip_$it.mp4", HEADERS) }

private val VideoPlaybackRequest.name: String get() = location.substringAfterLast('/').removeSuffix(".mp4")
