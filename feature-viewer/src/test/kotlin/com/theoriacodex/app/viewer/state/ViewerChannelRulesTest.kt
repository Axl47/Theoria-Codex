package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerChannelRulesTest {
    private val identity = ViewerSessionIdentity(value = "channel", queryHash = "query")
    private var now = 0L

    @Test fun `a still moves on five seconds after it is ready`() {
        var state = channel(post("a", IMAGE), post("b", IMAGE))
        now = 2_000L
        state = state.ready()
        assertEquals(ViewerDeadline(state.visit, 7_000L, ViewerDeadlineReason.STILL), state.channelDeadline())
        now = 6_999L
        assertEquals(0, state.due().currentPageIndex)
        now = 7_000L
        assertEquals(1, state.due().currentPageIndex)
        assertTrue(state.due().controls.slideshow)
    }

    @Test fun `a deadline from an earlier visit is ignored`() {
        val state = channel(post("a", IMAGE), post("b", IMAGE)).ready()
        now = 10_000L
        assertEquals(0, state.act(ViewerAction.AdvanceDue(state.visit - 1)).currentPageIndex)
    }

    @Test fun `media that never gets ready is skipped thirty seconds after it was chosen, even after a moment of readiness (ADR 0259)`() {
        var state = channel(post("a", GIF), post("b", IMAGE))
        now = 10_000L
        state = state.ready()
        val media = requireNotNull(state.currentMedia)
        state = state.act(ViewerAction.MediaReady(identity, media.key, media.loadGeneration, ready = false))
        assertEquals(ViewerDeadline(state.visit, 30_000L, ViewerDeadlineReason.NOT_READY), state.channelDeadline())
        now = 30_000L
        state = state.due()
        assertEquals(1, state.currentPageIndex)
        assertEquals(1, state.channel.failures)
    }

    @Test fun `an animation that decoded as a still moves on five seconds after it is ready (ADR 0259)`() {
        var state = channel(post("a", GIF), post("b", IMAGE)).ready()
        val media = requireNotNull(state.currentMedia)
        assertEquals(ViewerDeadlineReason.UNTIMED, state.channelDeadline()?.reason)
        state = state.act(ViewerAction.DecodedStill(identity, media.key, media.loadGeneration))
        assertEquals(ViewerDeadline(state.visit, VIEWER_SLIDESHOW_IMAGE_MS, ViewerDeadlineReason.STILL), state.channelDeadline())
        now = VIEWER_SLIDESHOW_IMAGE_MS
        assertEquals(1, state.due().currentPageIndex)
    }

    @Test fun `media a lookup replaces gets its own five seconds from when the new file is ready (ADR 0259)`() {
        var state = channel(post("a", IMAGE), post("b", IMAGE)).ready()
        now = 4_000L
        state = state.act(ViewerAction.ResolutionCompleted(identity, post("a", VIDEO)))
        assertEquals(false, state.currentMedia?.ready)
        state = state.ready()
        now = 6_000L
        assertEquals(0, state.complete(looped = true).currentPageIndex)
        now = 9_000L
        assertEquals(1, state.complete(looped = true).currentPageIndex)
    }

    @Test fun `a lookup that returns the file already on screen keeps its five seconds (ADR 0259)`() {
        val still = post("a", IMAGE)
        var state = channel(still, post("b", IMAGE)).ready()
        now = 4_000L
        state = state.act(ViewerAction.ResolutionCompleted(identity, still.copy(title = "refreshed", media = still.media.map { it.copy(width = 100, height = 200) })))
        assertEquals(ViewerDeadline(state.visit, 5_000L, ViewerDeadlineReason.STILL), state.channelDeadline())
        now = 5_000L
        assertEquals(1, state.due().currentPageIndex)
    }

    @Test fun `a lookup that returns the clip already playing keeps its length, its replay and its pause (ADR 0259)`() {
        val clip = post("a", VIDEO)
        val playing = channel(clip, post("b", IMAGE)).ready().duration(8_000L)
        val refreshed = playing.act(ViewerAction.ResolutionCompleted(identity, clip.copy(title = "refreshed")))
        assertEquals(playing.channelDeadline(), refreshed.channelDeadline())
        assertEquals(playing.controls, refreshed.controls)
        val paused = playing.act(ViewerAction.Pause)
        assertEquals(paused.controls, paused.act(ViewerAction.ResolutionCompleted(identity, clip)).controls)
    }

    @Test fun `a lookup that returns the file that failed keeps its failure`() {
        val still = post("a", IMAGE)
        val failed = createViewerUiState(identity, listOf(still)).fail()
        val refreshed = failed.act(ViewerAction.ResolutionCompleted(identity, still))
        assertEquals(failed.mediaError, refreshed.mediaError)
        assertEquals(failed.currentMedia, refreshed.currentMedia)
        assertNull(failed.act(ViewerAction.ResolutionCompleted(identity, post("a", GIF))).mediaError)
    }

    @Test fun `a lookup keeps each half of a pair whose file it returns, and loads the half it moved (ADR 0259)`() {
        val pair = post("a", IMAGE, IMAGE, IMAGE)
        var state = channel(pair, post("b", IMAGE)).ready()
        val second = requireNotNull(state.currentPage).media[1]
        now = 3_000L
        state = state.act(ViewerAction.MediaReady(identity, second.key, second.loadGeneration))
            .act(ViewerAction.ReadThrough(identity, pair.id, ViewerReadThrough(selected = 0, last = 1)))
        now = 4_000L
        val same = state.act(ViewerAction.ResolutionCompleted(identity, pair.copy(title = "refreshed")))
        assertEquals(listOf(true, true, false), same.currentPage?.media?.map { it.ready })
        assertEquals(1, same.currentPage?.readThroughIndex)
        assertEquals(ViewerDeadline(state.visit, 8_000L, ViewerDeadlineReason.STILL), same.channelDeadline())
        val moved = state.act(ViewerAction.ResolutionCompleted(identity, pair.copy(media = pair.media.mapIndexed { index, ref -> if (index == 1) ref.copy(url = "https://media.example/moved.jpeg") else ref })))
        assertEquals(listOf(true, false, false), moved.currentPage?.media?.map { it.ready })
    }

    @Test fun `a gallery listed short keeps the pages on screen when its lookup adds the rest (ADR 0259)`() {
        val whole = post("a", IMAGE, IMAGE, IMAGE)
        val short = whole.copy(media = whole.media.take(2), mediaCount = 3)
        var state = createViewerUiState(identity, listOf(short), requiresResolution = { true }).act(ViewerAction.SetSlideshow(true)).ready()
        val second = requireNotNull(state.currentPage).media[1]
        state = state.act(ViewerAction.MediaReady(identity, second.key, second.loadGeneration))
            .act(ViewerAction.ReadThrough(identity, short.id, ViewerReadThrough(selected = 0, last = 1)))
        now = 2_000L
        state = state.act(ViewerAction.ResolutionCompleted(identity, whole))
        assertEquals(listOf(true, true, false), state.currentPage?.media?.map { it.ready })
        assertEquals(1, state.currentPage?.readThroughIndex)
        assertEquals(ViewerDeadline(state.visit, 5_000L, ViewerDeadlineReason.STILL), state.channelDeadline())
    }

    @Test fun `a renderer that reports loading on its own restart keeps the visit's anchor and leaves at the first end past five seconds (ADR 0259)`() {
        var state = channel(post("a", GIF), post("b", IMAGE)).ready()
        for (end in 1..4) {
            now = end * 1_000L
            state = state.complete()
            assertEquals(0, state.currentPageIndex)
            val media = requireNotNull(state.currentMedia)
            state = state.act(ViewerAction.MediaReady(identity, media.key, media.loadGeneration, ready = false))
            now += 100L
            state = state.ready()
        }
        now = 5_000L
        assertEquals(1, state.complete().currentPageIndex)
    }

    @Test fun `a video moves on at the first loop past five seconds, even in loop mode`() {
        var state = channel(post("a", VIDEO), post("b", IMAGE)).ready()
        assertEquals(ViewerPlaybackMode.LOOP, state.controls.playbackMode)
        assertTrue(state.repeatsVideo)
        now = 3_000L
        assertEquals(0, state.complete(looped = true).currentPageIndex)
        now = 6_000L
        assertEquals(1, state.complete(looped = true).currentPageIndex)
    }

    @Test fun `a one second GIF replays until five seconds and leaves at the end of that loop (ADR 0259)`() {
        var state = channel(post("a", GIF), post("b", IMAGE)).ready()
        (1..4).forEach { second ->
            now = second * 1_000L
            val restarts = state.controls.playback.restartRequest
            state = state.complete()
            assertEquals(0, state.currentPageIndex)
            assertEquals(restarts + 1, state.controls.playback.restartRequest)
        }
        now = 5_000L
        assertEquals(1, state.complete().currentPageIndex)
    }

    @Test fun `starting a Channel restarts animated media from its first frame`() {
        val idle = createViewerUiState(identity, listOf(post("a", VIDEO)))
        assertEquals(idle.controls.playback.restartRequest + 1, idle.act(ViewerAction.SetSlideshow(true)).controls.playback.restartRequest)
    }

    @Test fun `media that cannot play is skipped at once and five failures in a row stop the Channel (ADR 0259)`() {
        var state = channel(*Array(7) { post("p$it", IMAGE) })
        repeat(4) { index ->
            state = state.fail()
            assertEquals(index + 1, state.currentPageIndex)
        }
        assertEquals(4, state.channel.failures)
        state = state.fail()
        assertEquals(4, state.currentPageIndex)
        assertFalse(state.controls.slideshow)
    }

    @Test fun `a run of posts whose lookups failed is skipped in one step and the Channel reaches the next good post`() {
        var state = channel(post("a", IMAGE), post("f1", IMAGE), post("f2", IMAGE), post("f3", IMAGE), post("e", IMAGE))
        listOf("f1", "f2", "f3").forEach { id -> state = state.act(ViewerAction.ResolutionFailed(identity, PostId(SourceKey.PIXIV, id), "gone", recoverable = false)) }
        state = state.ready()
        now = 5_000L
        state = state.due()
        assertEquals("e", state.currentPage?.post?.id?.sourcePostId)
        assertTrue(state.controls.slideshow)
        assertEquals(3, state.channel.failures)
    }

    @Test fun `a Channel that arrives on a page that already failed counts it as failed at once (ADR 0259)`() {
        var state = channel(post("a", IMAGE), post("b", IMAGE), post("c", IMAGE))
        val next = requireNotNull(state.pages[1].selectedMedia).key
        state = state.act(ViewerAction.MediaFailed(identity, ViewerMediaError.Recoverable(next, "x"), 0L)).ready()
        assertEquals(0, state.currentPageIndex)
        now = 5_000L
        state = state.due()
        assertEquals("c", state.currentPage?.post?.id?.sourcePostId)
        assertEquals(1, state.channel.failures)
        assertTrue(state.controls.slideshow)
    }

    @Test fun `a success resets the failure count`() {
        var state = channel(post("a", IMAGE), post("b", IMAGE), post("c", IMAGE)).fail().ready()
        assertEquals(1, state.channel.failures)
        now += 5_000L
        assertEquals(0, state.due().channel.failures)
    }

    @Test fun `a clip with a known length that stops reporting is skipped, an unknown length moves on as a success`() {
        val timed = channel(post("a", VIDEO), post("b", IMAGE)).ready().duration(10_000L)
        assertEquals(ViewerDeadline(timed.visit, 35_000L, ViewerDeadlineReason.STALLED), timed.channelDeadline())
        now = 35_000L
        assertEquals(1, timed.due().channel.failures)
        now = 0L
        val untimed = channel(post("a", GIF), post("b", IMAGE)).ready()
        now = VIEWER_CHANNEL_UNTIMED_MS
        assertEquals(1, untimed.due().currentPageIndex)
        assertEquals(0, untimed.due().channel.failures)
    }

    @Test fun `the end of a static list stops the Channel`() {
        val state = channel(post("a", IMAGE)).ready()
        now = 5_000L
        assertFalse(state.due().controls.slideshow)
    }

    @Test fun `the end of a live feed waits for the next page, takes it once, and stops after thirty seconds (ADR 0259)`() {
        var state = channel(post("a", IMAGE)).act(ViewerAction.SourceChanged(identity, ViewerSourceFacts(canLoadMore = true))).ready()
        now = 5_000L
        state = state.due()
        assertTrue(state.controls.slideshow)
        assertEquals(ViewerDeadline(state.visit, 35_000L, ViewerDeadlineReason.WAITED), state.channelDeadline())
        val arrived = state.act(ViewerAction.AppendPosts(identity, listOf(post("b", IMAGE))))
        assertEquals(1, arrived.currentPageIndex)
        assertNull(arrived.channel.finishedAtMs)
        now = 35_000L
        assertFalse(state.due().controls.slideshow)
        assertFalse(state.act(ViewerAction.SourceChanged(identity, ViewerSourceFacts(canLoadMore = true, pageFailed = true))).controls.slideshow)
    }

    @Test fun `a multi-page post plays every page, and a failed lookup skips the whole post`() {
        var state = channel(post("a", IMAGE, IMAGE), post("b", IMAGE)).ready()
        now = 5_000L
        state = state.due()
        assertEquals(0 to 1, state.currentPageIndex to state.currentPage?.selectedMediaIndex)
        val looked = createViewerUiState(identity, listOf(post("a", IMAGE, IMAGE), post("b", IMAGE)), requiresResolution = { it.id == PostId(SourceKey.PIXIV, "a") })
            .act(ViewerAction.SetSlideshow(true))
        val failed = looked.act(ViewerAction.ResolutionFailed(identity, PostId(SourceKey.PIXIV, "a"), "gone", recoverable = false))
        assertEquals(1, failed.currentPageIndex)
    }

    @Test fun `a pair stays five seconds from when both its pages are on screen, then leaves whole (ADR 0259)`() {
        var state = channel(post("a", IMAGE, IMAGE, IMAGE), post("b", IMAGE)).ready()
        now = 3_000L
        state = state.act(ViewerAction.ReadThrough(identity, state.pages[0].post.id, ViewerReadThrough(selected = 0, last = 1)))
        assertEquals(ViewerDeadline(state.visit, 8_000L, ViewerDeadlineReason.STILL), state.channelDeadline())
        now = 8_000L
        state = state.due()
        assertEquals(0 to 2, state.currentPageIndex to state.currentPage?.selectedMediaIndex)
        state = state.ready()
        now = 13_000L
        assertEquals(1, state.due().currentPageIndex)
    }

    @Test fun `a pair whose second page never came moves onto that page (ADR 0259)`() {
        val state = channel(post("a", IMAGE, IMAGE, IMAGE)).ready()
        now = 5_000L
        assertEquals(1, state.due().currentPage?.selectedMediaIndex)
    }

    @Test fun `the user always wins - pause, dismiss and a new session stop it, a hidden Viewer has no deadline (ADR 0259)`() {
        val state = channel(post("a", GIF), post("b", IMAGE)).ready()
        assertFalse(state.act(ViewerAction.Pause).controls.slideshow)
        assertFalse(state.act(ViewerAction.PrepareDismiss).controls.slideshow)
        assertFalse(state.act(ViewerAction.ReplaceSession(identity.copy(value = "other"), listOf(post("a", IMAGE)))).controls.slideshow)
        assertTrue(state.act(ViewerAction.ReplaceSession(identity, listOf(post("a", GIF), post("b", IMAGE), post("c", IMAGE)))).controls.slideshow)
        val hidden = state.act(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = true))
        assertNull(hidden.channelDeadline())
        now = 60_000L
        assertEquals(0, hidden.complete().currentPageIndex)
        val shown = hidden.act(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = false))
        assertEquals(60_000L, shown.channel.readyAtMs)
    }

    @Test fun `a Play launch starts the Channel once, as the slideshow button does - the same session coming back keeps the user's stop, and a series never starts one`() {
        val other = identity.copy(value = "played")
        val started = createViewerUiState(identity, listOf(post("a", IMAGE))).act(ViewerAction.ReplaceSession(other, listOf(post("a", IMAGE)), startsChannel = true))
        assertTrue(started.controls.slideshow)
        val stopped = started.act(ViewerAction.SetSlideshow(false))
        assertFalse(stopped.act(ViewerAction.ReplaceSession(other, listOf(post("a", IMAGE)), startsChannel = true)).controls.slideshow)
        val series = ViewerAction.ReplaceSession(identity.copy(value = "series"), listOf(post("a", IMAGE)), series = ViewerSeries.Watching(), startsChannel = true)
        assertFalse(stopped.act(series).controls.slideshow)
    }

    private fun channel(vararg posts: Post): ViewerUiState {
        now = 0L
        return createViewerUiState(identity, posts.toList()).act(ViewerAction.SetSlideshow(true))
    }

    private fun ViewerUiState.act(action: ViewerAction): ViewerUiState = reduceViewerState(this, action, now).state

    private fun ViewerUiState.due(): ViewerUiState = act(ViewerAction.AdvanceDue(visit))

    private fun ViewerUiState.ready(): ViewerUiState {
        val media = requireNotNull(currentMedia)
        return act(ViewerAction.MediaReady(identity, media.key, media.loadGeneration))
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

    private fun post(id: String, vararg kinds: String): Post {
        val refs = kinds.mapIndexed { index, mime ->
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
