package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerPlayNextRulesTest {
    private val identity = ViewerSessionIdentity(value = "play-next", queryHash = "query")
    private var now = 0L

    @Test fun `Play Next skips a clip that cannot play and goes on with the next post (ADR 0281)`() {
        val state = playNext(post("a", VIDEO), post("b", VIDEO), post("c", VIDEO)).ready().fail()
        assertEquals(1, state.currentPageIndex)
        assertEquals(1, state.channel.failures)
    }

    @Test fun `a one second clip replays until five seconds after it was ready and leaves at that loop's end (ADR 0281)`() {
        var state = playNext(post("a", VIDEO), post("b", VIDEO), post("c", VIDEO)).ready()
        (1..4).forEach { second ->
            now = second * 1_000L
            val restarts = state.controls.playback.restartRequest
            state = state.complete()
            assertEquals("still on the first post after $second s", 0, state.currentPageIndex)
            assertEquals(restarts + 1, state.controls.playback.restartRequest)
        }
        now = 5_000L
        assertEquals(1, state.complete().currentPageIndex)
        val long = playNext(post("a", VIDEO), post("b", VIDEO)).ready()
        now = 6_000L
        assertEquals("a six second clip leaves when it first ends", 1, long.complete().currentPageIndex)
    }

    @Test fun `a clip the player loops itself leaves at the first loop past five seconds, without a restart request (ADR 0281)`() {
        var state = playNext(post("a", VIDEO), post("b", VIDEO)).ready()
        (1..4).forEach { second ->
            now = second * 1_000L
            state = state.complete(looped = true)
            assertEquals("still on the first post after $second s", 0, state.currentPageIndex)
        }
        assertEquals(0L, state.controls.playback.restartRequest)
        now = 5_000L
        assertEquals(1, state.complete(looped = true).currentPageIndex)
    }

    @Test fun `Play Next rests on a still picture and on media that cannot play (ADR 0281)`() {
        var state = playNext(post("a", IMAGE), post("b", VIDEO)).ready()
        assertNull(state.channelDeadline())
        now = 60_000L
        state = state.due()
        assertEquals(0, state.currentPageIndex)
        state = state.fail()
        assertEquals("a still that fails stays", 0, state.currentPageIndex)
        assertEquals(0, state.channel.failures)
    }

    @Test fun `an animation that decoded as a still leaves five seconds after it is ready (ADR 0281)`() {
        var state = playNext(post("a", GIF), post("b", GIF)).ready().decodedStill()
        now = 4_999L
        state = state.due()
        assertEquals(0, state.currentPageIndex)
        now = 5_000L
        assertEquals(1, state.due().currentPageIndex)
    }

    @Test fun `a finger down, an open panel and the overview suspend Play Next, and reopening restarts the five seconds (ADR 0281)`() {
        var state = playNext(post("a", VIDEO, VIDEO), post("b", VIDEO)).ready()
        val first = state.currentMedia?.key
        listOf(
            ViewerAction.SetBlocker(ViewerBlocker.TOUCHING, active = true) to ViewerAction.SetBlocker(ViewerBlocker.TOUCHING, active = false),
            ViewerAction.ShowPanel(ViewerPanel.INFO) to ViewerAction.HidePanel(ViewerPanel.INFO),
            ViewerAction.SetOverviewVisible(true) to ViewerAction.SetOverviewVisible(false),
        ).forEach { (close, reopen) ->
            now += 6_000L
            state = state.act(close)
            assertNull("$close leaves a deadline", state.channelDeadline())
            assertEquals("$close lets a loop end move on", first, state.complete(looped = true).currentMedia?.key)
            state = state.act(reopen)
            now += 4_999L
            state = state.complete(looped = true)
            assertEquals("$reopen does not restart the five seconds", first, state.currentMedia?.key)
        }
        now += 1L
        assertNotEquals(first, state.complete(looped = true).currentMedia?.key)
    }

    @Test fun `a post reached by swiping back never moves on, and a forward swipe re-arms (ADR 0281)`() {
        var state = playNext(post("a", VIDEO), post("b", VIDEO), post("c", VIDEO)).ready()
            .act(ViewerAction.SelectPage(1)).act(ViewerAction.SelectPage(0)).ready()
        assertTrue(state.autoAdvanceHeld)
        assertFalse(state.act(ViewerAction.SetPlaybackMode(ViewerPlaybackMode.LOOP)).autoAdvanceHeld)
        listOf(5_000L, 60_000L, 3_600_000L).forEach { at ->
            now = at
            state = state.complete().due()
        }
        assertEquals(0, state.currentPageIndex)
        assertNull(state.channelDeadline())

        state = state.act(ViewerAction.SelectPage(1)).ready()
        assertFalse(state.autoAdvanceHeld)
        now += 5_000L
        assertEquals(2, state.complete().currentPageIndex)
        assertFalse(playNext(post("a", VIDEO)).autoAdvanceHeld)
    }

    @Test fun `pausing a clip keeps it paused when it reports ready again (ADR 0281)`() {
        var state = playNext(post("a", GIF), post("b", GIF)).ready().act(ViewerAction.Pause)
        assertEquals(ViewerPlaybackMode.NEXT, state.controls.playbackMode)
        val media = requireNotNull(state.currentMedia)
        state = state.act(ViewerAction.MediaReady(identity, media.key, media.loadGeneration, ready = false))
        assertNull("a paused clip that rebuffers gets a deadline", state.channelDeadline())
        state = state.ready()
        assertFalse(state.controls.playback.playing)
        assertNull(state.decodedStill().channelDeadline())
        now = 60_000L
        assertEquals(0, state.due().currentPageIndex)
        assertFalse(state.due().controls.playback.playing)
    }

    @Test fun `the last clip stops as completed and a page that arrives later does not move it (ADR 0281)`() {
        var state = playNext(post("a", VIDEO)).ready()
        now = 5_000L
        state = state.complete()
        assertFalse(state.controls.playback.playing)
        assertTrue(state.controls.playback.completed)
        assertNull(state.channel.finishedAtMs)
        now = 600_000L
        assertEquals(0, state.act(ViewerAction.AppendPosts(identity, listOf(post("b", VIDEO)))).currentPageIndex)
    }

    @Test fun `the end of a live feed waits for the next page and takes it once (ADR 0281)`() {
        var state = playNext(post("a", VIDEO)).act(ViewerAction.SourceChanged(identity, ViewerSourceFacts(canLoadMore = true))).ready()
        now = 5_000L
        state = state.complete()
        assertNotNull(state.channel.finishedAtMs)
        assertEquals(ViewerDeadlineReason.WAITED, state.channelDeadline()?.reason)
        now = 5_000L + VIEWER_CHANNEL_WAIT_MS
        assertTrue("thirty seconds without a page ends on the last clip", state.due().controls.playback.completed)
        state = state.act(ViewerAction.AppendPosts(identity, listOf(post("b", VIDEO))))
        assertEquals(1, state.currentPageIndex)
        assertEquals(1, state.act(ViewerAction.AppendPosts(identity, listOf(post("c", VIDEO)))).currentPageIndex)
    }

    @Test fun `pausing while waiting for the next page cancels the pending advance so arriving posts stay paused (ADR 0281)`() {
        var state = playNext(post("a", VIDEO)).act(ViewerAction.SourceChanged(identity, ViewerSourceFacts(canLoadMore = true))).ready()
        now = 5_000L
        state = state.complete()
        assertNotNull(state.channel.finishedAtMs)

        state = state.act(ViewerAction.Pause)
        assertFalse(state.controls.playback.playing)
        assertNull(state.channel.finishedAtMs)
        assertNull(state.channelDeadline())

        state = state.act(ViewerAction.AppendPosts(identity, listOf(post("b", VIDEO))))
        assertEquals(0, state.currentPageIndex)
        assertFalse(state.controls.playback.playing)
        assertNull(state.channelDeadline())

        state = state.act(ViewerAction.Play)
        assertEquals(0, state.currentPageIndex)
        assertTrue(state.controls.playback.playing)
    }

    @Test fun `pausing while a clip is loading prevents a later media failure from skipping it (ADR 0281)`() {
        var state = playNext(post("a", VIDEO), post("b", VIDEO)).act(ViewerAction.Pause)
        assertFalse(state.controls.playback.playing)
        assertNull(state.channelDeadline())

        state = state.fail()
        assertEquals(0, state.currentPageIndex)
        assertFalse(state.controls.playback.playing)
        assertEquals(0, state.channel.failures)
        assertNull(state.channelDeadline())

        state = state.act(ViewerAction.RetryMedia).fail()
        assertEquals(1, state.currentPageIndex)
        assertEquals(1, state.channel.failures)
    }

    @Test fun `five failures in a row hold Play Next, and a forward swipe starts a new run (ADR 0281)`() {
        var state = playNext(*Array(8) { post("p$it", VIDEO) })
        repeat(4) { index ->
            state = state.fail()
            assertEquals(index + 1, state.currentPageIndex)
        }
        state = state.fail()
        assertEquals(4, state.currentPageIndex)
        assertTrue(state.autoAdvanceHeld)
        assertNull(state.channelDeadline())

        state = state.act(ViewerAction.SelectPage(5))
        assertFalse(state.autoAdvanceHeld)
        state = state.fail()
        assertEquals(6, state.currentPageIndex)
        assertEquals(1, state.channel.failures)
    }

    @Test fun `a clip not ready after thirty seconds is skipped, and one that stops reporting or has no known length moves on as in a Channel (ADR 0281)`() {
        var state = playNext(post("a", VIDEO), post("b", VIDEO), post("c", VIDEO), post("d", VIDEO))
        now = VIEWER_CHANNEL_LOAD_MS - 1L
        assertEquals(0, state.due().currentPageIndex)
        now = VIEWER_CHANNEL_LOAD_MS
        state = state.due()
        assertEquals(1, state.currentPageIndex)
        state = state.ready().duration(2_000L)
        now += VIEWER_SLIDESHOW_IMAGE_MS + VIEWER_CHANNEL_STALL_SLACK_MS
        state = state.due()
        assertEquals(2, state.currentPageIndex)
        assertEquals(2, state.channel.failures)
        state = state.ready()
        now += VIEWER_CHANNEL_UNTIMED_MS
        state = state.due()
        assertEquals(3, state.currentPageIndex)
        assertEquals(0, state.channel.failures)
    }

    @Test fun `turning Play Next off with a finger down leaves no blocker behind (ADR 0281)`() {
        val touched = playNext(post("a", VIDEO)).act(ViewerAction.SetBlocker(ViewerBlocker.TOUCHING, active = true))
        assertEquals(setOf(ViewerBlocker.TOUCHING), touched.blockers)
        assertTrue(touched.act(ViewerAction.SetPlaybackMode(ViewerPlaybackMode.LOOP)).blockers.isEmpty())
    }

    @Test fun `an episode moves to the next episode when it ends, with no floor and no repeat (ADR 0281)`() {
        val episodes = listOf(post("e1", VIDEO), post("e2", VIDEO))
        val state = ViewerUiState.Empty.act(ViewerAction.ReplaceSession(identity, episodes, series = ViewerSeries.Watching()))
            .act(ViewerAction.SetPlaybackMode(ViewerPlaybackMode.NEXT))
        assertFalse(state.repeatsVideo)
        assertEquals(1, state.complete().currentPageIndex)
    }

    private fun playNext(vararg posts: Post): ViewerUiState {
        now = 0L
        return createViewerUiState(identity, posts.toList()).act(ViewerAction.SetPlaybackMode(ViewerPlaybackMode.NEXT))
    }

    private fun ViewerUiState.act(action: ViewerAction): ViewerUiState = reduceViewerState(this, action, now).state

    private fun ViewerUiState.due(): ViewerUiState = act(ViewerAction.AdvanceDue(visit))

    private fun ViewerUiState.ready(): ViewerUiState {
        val media = requireNotNull(currentMedia)
        return act(ViewerAction.MediaReady(identity, media.key, media.loadGeneration))
    }

    private fun ViewerUiState.decodedStill(): ViewerUiState {
        val media = requireNotNull(currentMedia)
        return act(ViewerAction.DecodedStill(identity, media.key, media.loadGeneration))
    }

    private fun ViewerUiState.duration(ms: Long): ViewerUiState {
        val media = requireNotNull(currentMedia)
        return act(ViewerAction.DurationKnown(identity, media.key, media.loadGeneration, ms))
    }

    private fun ViewerUiState.fail(): ViewerUiState {
        val media = requireNotNull(currentMedia)
        return act(ViewerAction.MediaFailed(identity, ViewerMediaError.Recoverable(media.key, "x"), media.loadGeneration))
    }

    private fun ViewerUiState.complete(looped: Boolean = false): ViewerUiState {
        val media = requireNotNull(currentMedia)
        return act(ViewerAction.PlaybackCompleted(identity, media.key, media.loadGeneration, looped))
    }

    private fun post(id: String, vararg mimes: String): Post {
        val refs = mimes.mapIndexed { index, mime ->
            ImageRef(url = "https://media.example/$id-$index.${mime.substringAfter('/')}", localPath = null, mime = mime, progressiveUrls = emptyList())
        }
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = refs.first(), full = refs.first(), media = refs, pageUrl = null,
            width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
        )
    }

    private companion object {
        const val IMAGE = "image/jpeg"
        const val VIDEO = "video/mp4"
        const val GIF = "image/gif"
    }
}
